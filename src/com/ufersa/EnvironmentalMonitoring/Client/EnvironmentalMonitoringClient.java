package com.ufersa.EnvironmentalMonitoring.Client;

import com.ufersa.EnvironmentalMonitoring.Server.DataCenterInterface;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.rmi.NotBoundException;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.security.*;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.Scanner;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;

public class EnvironmentalMonitoringClient {
    DataCenterInterface stub;
    private final String id;
    private final String password;
    private String authToken = null;
    private final String authServerHost;
    private final int authServerPort;
    private final String registryHost;
    private final int registryPort;
    private final DatagramSocket socket;
    private final ScheduledExecutorService executor;
    private String dataCenterPublicKeyBase64 = null;

    public EnvironmentalMonitoringClient() {
        this("admin", "admin123", "localhost", 12000, "localhost", 11000);
    }

    public EnvironmentalMonitoringClient(String id, String password, String registryHost, int registryPort, String authServerHost, int authServerPort) {
        this.id = id;
        this.password = password;
        this.registryHost = registryHost;
        this.registryPort = registryPort;
        this.authServerHost = authServerHost;
        this.authServerPort = authServerPort;
        this.executor = Executors.newScheduledThreadPool(1);

        try {
            socket = new DatagramSocket();
        } catch (Exception e) {
            throw new RuntimeException("Unable to create UDP socket: " + e.getMessage(), e);
        }

        // Authenticate and locate before starting the periodic loop
        requestTokenBlocking();
        locateDataCenterBlocking();

        System.out.println("Client authenticated and DataCenter located, starting loop...");
        loop();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            executor.shutdownNow();
            socket.close();
            System.out.println("Client shutdown completed.");
        }));
    }

    // Bloqueia até receber um token válido (com tentativas)
    private void requestTokenBlocking() {
        String request = "request_token client " + this.id + " " + this.password;
        while (this.authToken == null) {
            try {
                byte[] reqBytes = request.getBytes(StandardCharsets.UTF_8);
                DatagramPacket req = new DatagramPacket(reqBytes, reqBytes.length, InetAddress.getByName(authServerHost), authServerPort);
                socket.send(req);

                DatagramPacket response = new DatagramPacket(new byte[1024], 1024);
                socket.setSoTimeout(5000);
                socket.receive(response);

                String resp = new String(response.getData(), 0, response.getLength(), StandardCharsets.UTF_8);
                if (resp.equals("unknown_client") || resp.equals("invalid_credentials") || resp.equals("invalid_request")) {
                    System.out.println("Auth server responded with error: " + resp);
                    // Não faz retry infinito para credenciais inválidas
                    break;
                }

                this.authToken = resp;
                System.out.println(STR."Received auth token: \{this.authToken}");
            } catch (java.net.SocketTimeoutException e) {
                System.out.println("No response from Auth Server for token request, retrying...");
                try { Thread.sleep(1000); } catch (InterruptedException ignored) {}
            } catch (IOException e) {
                System.err.println(STR."Error while requesting token: \{e.getMessage()}");
                try { Thread.sleep(1000); } catch (InterruptedException ignored) {}
            }
        }
    }

    // Bloqueia até localizar o DataCenter via Locator Service (UDP) e então via RMI
    private void locateDataCenterBlocking() {
        String dataCenterHost = null;
        int dataCenterPort = -1;

        // First ask the locator service (UDP on port 10000) for the datacenter info
        while (dataCenterHost == null) {
            try {
                String locateRequest = "locate datacenter";
                byte[] requestBytes = locateRequest.getBytes(StandardCharsets.UTF_8);
                DatagramPacket req = new DatagramPacket(requestBytes, requestBytes.length, InetAddress.getByName(this.registryHost), 10000);
                socket.send(req);

                DatagramPacket resp = new DatagramPacket(new byte[4096], 4096);
                socket.setSoTimeout(5000);
                socket.receive(resp);
                String respStr = new String(resp.getData(), 0, resp.getLength(), StandardCharsets.UTF_8);

                if (respStr.equals("not_found") || respStr.equals("invalid")) {
                    System.out.println("Locator service responded with: " + respStr + ", retrying in 1s...");
                    try { Thread.sleep(1000); } catch (InterruptedException ignored) {}
                    continue;
                }

                // Formato da resposta: <endereço> <porta> <chave_pública_base64>
                String[] parts = respStr.split(" ", 3);
                if (parts.length < 3) {
                    System.out.println("Invalid response format from Locator Service, retrying...");
                    try { Thread.sleep(1000); } catch (InterruptedException ignored) {}
                    continue;
                }

                dataCenterHost = parts[0];
                dataCenterPort = Integer.parseInt(parts[1]);
                dataCenterPublicKeyBase64 = parts[2];

                System.out.println("Locator answered DataCenter info:");
                System.out.println("  Host: " + dataCenterHost);
                System.out.println("  Port: " + dataCenterPort);
                System.out.println("  Public Key: " + dataCenterPublicKeyBase64.substring(0, Math.min(50, dataCenterPublicKeyBase64.length())) + "...");

            } catch (java.net.SocketTimeoutException e) {
                System.out.println("No response from Locator Service, retrying...");
            } catch (IOException | NumberFormatException e) {
                System.err.println("Error contacting Locator Service: " + e.getMessage());
                try { Thread.sleep(1000); } catch (InterruptedException ignored) {}
            }
        }

        // Now connect to ACLFirewall (porta 14000) instead of DataCenter directly
        while (this.stub == null) {
            try {
                // Conectar ao ACLFirewall na porta 14000 (gateway com validação ACL)
                this.stub = (DataCenterInterface) LocateRegistry.getRegistry("localhost", 14000).lookup("ACLDataCenter");
                System.out.println("Connected to ACLFirewall RMI at localhost:14000");
                break;
            } catch (RemoteException | NotBoundException e) {
                System.out.println("Unable to locate ACLFirewall via RMI (localhost:14000), retrying in 1s...");
                try { Thread.sleep(1000); } catch (InterruptedException ignored) {}
            }
        }
    }

    private void loop() {
        Scanner in = new Scanner(System.in);
        String input = "";

        System.out.println("""
                Type report to lookup the latest report.
                Type report [sensorId] [startDate: YYYY-MM-DDTHH:MM] [endDate: YYYY-MM-DDTHH:MM] to get a specific report.
                Type exit to quit.
                """);
        while (!input.equals("exit")){
            input = in.nextLine();
            if (input.startsWith("report")) {
                String[] parts = input.split(" ");
                String sensorId = "SENSOR-001";
                String startDate = LocalDateTime.now().minusMinutes(5).toString();
                String endDate = LocalDateTime.now().toString();

                if (parts.length == 4) {
                    sensorId = parts[1];
                    startDate = parts[2];
                    endDate = parts[3];
                }

                try {
                    // Gerar chave AES
                    SecretKey aesKey = generateAESKey();

                    // Gerar IV aleatório
                    byte[] iv = new byte[16];
                    SecureRandom random = new SecureRandom();
                    random.nextBytes(iv);

                    // Criptografar parâmetros com AES (incluindo o token!)
                    String encryptedToken = encryptWithAES(this.authToken, aesKey, iv);
                    String encryptedSensorId = encryptWithAES(sensorId, aesKey, iv);
                    String encryptedStartDate = encryptWithAES(startDate, aesKey, iv);
                    String encryptedEndDate = encryptWithAES(endDate, aesKey, iv);

                    // Criar e criptografar cabeçalho (APENAS chave AES + IV com RSA)
                    String encryptedHeader = createEncryptedHeader(aesKey, iv);

                    // Chamar generateReport com token criptografado como primeiro parâmetro
                    String report = stub.generateReport(encryptedHeader, encryptedToken, encryptedSensorId, encryptedStartDate, encryptedEndDate);
                    System.out.println("Received report:\n" + report);
                } catch (RemoteException e) {
                    System.err.println("Error while requesting report: " + e.getMessage());
                } catch (Exception e) {
                    System.err.println("Error encrypting request: " + e.getMessage());
                    e.printStackTrace();
                }
            } else if (!input.equals("exit")) {
                System.out.println("Unknown command. Please type 'report' or 'exit'.");
            }
        }
    }

    private SecretKey generateAESKey() throws NoSuchAlgorithmException {
        KeyGenerator keyGen = KeyGenerator.getInstance("AES");
        keyGen.init(256);
        return keyGen.generateKey();
    }

    private String encryptWithAES(String data, SecretKey aesKey, byte[] iv) throws Exception {
        Cipher aesCipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        aesCipher.init(Cipher.ENCRYPT_MODE, aesKey, new IvParameterSpec(iv));
        byte[] encryptedData = aesCipher.doFinal(data.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(encryptedData);
    }

    private String createEncryptedHeader(SecretKey aesKey, byte[] iv) throws Exception {
        // Preparar cabeçalho: chave_aes_base64|iv_base64|algoritmo|tamanho
        String aesKeyBase64 = Base64.getEncoder().encodeToString(aesKey.getEncoded());
        String ivBase64 = Base64.getEncoder().encodeToString(iv);
        String header = String.format("%s|%s|AES/CBC/PKCS5Padding|256",
            aesKeyBase64,
            ivBase64);

        // Criptografar cabeçalho com RSA usando chave pública do DataCenter
        byte[] dataCenterPublicKeyBytes = Base64.getDecoder().decode(dataCenterPublicKeyBase64);
        KeyFactory keyFactory = KeyFactory.getInstance("RSA");
        PublicKey dataCenterPublicKey = keyFactory.generatePublic(
            new java.security.spec.X509EncodedKeySpec(dataCenterPublicKeyBytes));

        Cipher rsaCipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        rsaCipher.init(Cipher.ENCRYPT_MODE, dataCenterPublicKey);
        byte[] encryptedHeader = rsaCipher.doFinal(header.getBytes(StandardCharsets.UTF_8));

        return Base64.getEncoder().encodeToString(encryptedHeader);
    }

    public static void main(String[] args) {
        String id = "admin";
        String password = "admin123";
        String registryHost = "localhost";
        int registryPort = 12000;
        String authHost = "localhost";
        int authPort = 11000;

        new EnvironmentalMonitoringClient(id, password, registryHost, registryPort, authHost, authPort);
    }
}
