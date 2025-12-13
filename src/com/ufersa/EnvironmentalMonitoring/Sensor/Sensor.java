package com.ufersa.EnvironmentalMonitoring.Sensor;
import com.ufersa.EnvironmentalMonitoring.Shared.SampleData;

import java.io.IOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.X509EncodedKeySpec;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;

public class Sensor{
    private final ThreadLocalRandom rnd;
    private final String id;
    private final DatagramSocket socket;
    private final ScheduledExecutorService executor;
    private final String location;
    private String edgeServerAddress;
    private int edgeServerPort;
    private PublicKey edgeServerPublicKey;
    private SecretKey aesKey;
    private String authToken = null;
    private final String authServerAddress = "127.0.0.1";

    // Firewall configuration
    private final String firewallAddress = "localhost";
    private final int firewallPort = 8080;

    // Service addresses (final destinations)
    private final String locatorServiceAddress = "127.0.0.1";
    private final int locatorServicePort = 10000;
    private final int authServicePort = 11000;

    public Sensor(String id, String location, InetAddress bindAddress){
        this.location = location;
        this.id = id;
        this.rnd = ThreadLocalRandom.current();
        executor = Executors.newScheduledThreadPool(1);
        try {
            socket = new DatagramSocket(0, bindAddress); // porta aleatória
            requestToken();
            requestEdgeServer();
            generateAESKey();
            System.out.println("Starting data capture loop...");
            executor.scheduleAtFixedRate(this::loop, 0, 3, TimeUnit.SECONDS);
            executor.scheduleAtFixedRate(this::requestToken, 10, 10, TimeUnit.MINUTES);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                executor.shutdownNow();
                socket.close();
                System.out.println("Sensor shutdown completed.");
            }));
        } catch (SocketException e) {
            System.err.println("Failed to create socket: " + e.getMessage());
            throw new RuntimeException(e);
        }
    }

    private void requestToken(){
        this.authToken = null;
        String payload = "request_token device " + this.id;

        // Formato: DESTINO_IP:DESTINO_PORTA|PAYLOAD
        String messageWithHeader = authServerAddress + ":" + authServicePort + "|" + payload;

        try {
            byte[] messageBytes = messageWithHeader.getBytes(StandardCharsets.UTF_8);

            // Enviar para FIREWALL (não mais diretamente para AuthService)
            socket.send(
                    new DatagramPacket(
                            messageBytes,
                            messageBytes.length,
                            java.net.InetAddress.getByName(firewallAddress),
                            firewallPort
                    )
            );

            System.out.println("Token request sent via Firewall to AuthService");

            DatagramPacket response = new DatagramPacket(new byte[256], 256);
            socket.setSoTimeout(5000);
            socket.receive(response);
            String responseStr = new String(response.getData(), 0, response.getLength());
            this.authToken = responseStr;
            System.out.println("Received new auth token: " + this.authToken);
        } catch (SocketTimeoutException e) {
            System.out.println("No response from Auth Server for token request.");
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private void requestEdgeServer(){
        String locationTesting = this.location;
        while (true) {
            try {
                String payload = "locate " + locationTesting;

                // Formato: DESTINO_IP:DESTINO_PORTA|PAYLOAD
                String messageWithHeader = locatorServiceAddress + ":" + locatorServicePort + "|" + payload;
                byte[] requestBytes = messageWithHeader.getBytes(StandardCharsets.UTF_8);

                // Enviar para FIREWALL (não mais diretamente para LocatorServer)
                DatagramPacket request = new DatagramPacket(
                        requestBytes,
                        requestBytes.length,
                        java.net.InetAddress.getByName(firewallAddress),
                        firewallPort
                );
                socket.send(request);

                System.out.println("Edge Server request sent via Firewall to LocatorService");

                DatagramPacket response = new DatagramPacket(new byte[1024], 1024);
                socket.setSoTimeout(5000);
                socket.receive(response);
                String responseStr = new String(response.getData(), 0, response.getLength());
                if (responseStr.equals("not_found") || responseStr.equals("invalid")){
                    System.out.println("Edge Server not found for location: " + location);
                    locationTesting = "location1"; // testar outra location
                    continue;
                }

                // Parse da resposta: "<endereço> <porta> <chave_pública_base64>"
                String[] responseParts = responseStr.split(" ");
                if (responseParts.length < 3) {
                    System.err.println("Invalid response format from Locator Server");
                    continue;
                }

                this.edgeServerAddress = responseParts[0];
                this.edgeServerPort = Integer.parseInt(responseParts[1]);
                String publicKeyBase64 = responseParts[2];

                // Converter a chave pública de Base64 para PublicKey
                byte[] publicKeyBytes = Base64.getDecoder().decode(publicKeyBase64);
                X509EncodedKeySpec keySpec = new X509EncodedKeySpec(publicKeyBytes);
                KeyFactory keyFactory = KeyFactory.getInstance("RSA");
                this.edgeServerPublicKey = keyFactory.generatePublic(keySpec);

                System.out.println("Edge Server found at address: " + edgeServerAddress + ":" + edgeServerPort);
                System.out.println("Edge Server public key received and stored.");
                break;
            } catch (SocketTimeoutException e) {
                System.out.println("No response from Locator Server, retrying...");
            } catch (Exception e) {
                System.err.println("Error requesting Edge Server: " + e.getMessage());
            }
        }
    }

    private void generateAESKey() {
        try {
            KeyGenerator keyGen = KeyGenerator.getInstance("AES");
            keyGen.init(256, new SecureRandom());
            this.aesKey = keyGen.generateKey();
            System.out.println("AES key generated successfully.");
        } catch (Exception e) {
            System.err.println("Error generating AES key: " + e.getMessage());
            throw new RuntimeException(e);
        }
    }

    private void loop(){
        if (this.authToken == null) {
            System.out.println("No auth token available, skipping data send.");
            return;
        }

        try {
            SampleData data = captureData();
            System.out.println("captured data: \n" + data);

            // Gerar IV aleatório para esta mensagem (16 bytes para AES)
            byte[] iv = new byte[16];
            SecureRandom random = new SecureRandom();
            random.nextBytes(iv);

            // Criptografar os dados com AES/CBC/PKCS5Padding
            Cipher aesCipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            aesCipher.init(Cipher.ENCRYPT_MODE, aesKey, new IvParameterSpec(iv));
            byte[] encryptedData = aesCipher.doFinal(data.toString().getBytes(StandardCharsets.UTF_8));

            // Codificar dados criptografados e IV em Base64
            String encryptedDataBase64 = Base64.getEncoder().encodeToString(encryptedData);
            String ivBase64 = Base64.getEncoder().encodeToString(iv);

            // Preparar cabeçalho: token + chave AES + IV + algoritmo + tamanho da chave
            String aesKeyBase64 = Base64.getEncoder().encodeToString(aesKey.getEncoded());
            String header = String.format("%s|%s|%s|%s|%d",
                this.authToken,
                aesKeyBase64,
                ivBase64,
                aesKey.getAlgorithm(),
                aesKey.getEncoded().length * 8);

            // Criptografar cabeçalho com RSA usando chave pública do EdgeServer
            Cipher rsaCipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
            rsaCipher.init(Cipher.ENCRYPT_MODE, edgeServerPublicKey);
            byte[] encryptedHeader = rsaCipher.doFinal(header.getBytes(StandardCharsets.UTF_8));
            String encryptedHeaderBase64 = Base64.getEncoder().encodeToString(encryptedHeader);

            // Formato da mensagem criptografada: <cabeçalho_criptografado_base64>|<dados_criptografados_base64>
            String encryptedPayload = encryptedHeaderBase64 + "|" + encryptedDataBase64;

            // Formato FINAL com cabeçalho de roteamento do Firewall: DESTINO_IP:DESTINO_PORTA|PAYLOAD
            String messageWithRoutingHeader = edgeServerAddress + ":" + edgeServerPort + "|" + encryptedPayload;

            byte[] messageBytes = messageWithRoutingHeader.getBytes(StandardCharsets.UTF_8);

            // Enviar para FIREWALL (não mais diretamente para EdgeServer)
            DatagramPacket packet = new DatagramPacket(
                messageBytes,
                messageBytes.length,
                java.net.InetAddress.getByName(firewallAddress),
                firewallPort
            );
            socket.send(packet);

            System.out.println("Encrypted data sent via Firewall to EdgeServer (" + edgeServerAddress + ":" + edgeServerPort + ")");
        } catch (Exception e) {
            System.err.println("erro ao enviar dados: " + e.getMessage());
            e.printStackTrace();
        }
    }

    public int getEdgeServerPort() {
        return edgeServerPort;
    }

    private SampleData captureData(){
        double temperature = Math.round(rnd.nextDouble(-10.0, 50.0) * 10.0) / 10.0; // °C
        double humidity = Math.round(rnd.nextDouble(0.0, 100.0) * 10.0) / 10.0; // %
        double co2 = Math.round(rnd.nextDouble(400.0, 2000.0) * 10.0) / 10.0; // ppm
        double co = Math.round(rnd.nextDouble(0.0, 10.0) * 100.0) / 100.0; // ppm
        double no2 = Math.round(rnd.nextDouble(0.0, 200.0) * 100.0) / 100.0; // ppb
        double so2 = Math.round(rnd.nextDouble(0.0, 500.0) * 100.0) / 100.0; // ppb
        double pm25 = Math.round(rnd.nextDouble(0.0, 500.0) * 10.0) / 10.0; // µg/m³
        double pm10 = Math.round(rnd.nextDouble(0.0, 600.0) * 10.0) / 10.0; // µg/m³
        double noiseDb = Math.round(rnd.nextDouble(20.0, 120.0) * 10.0) / 10.0; // dB
        double uvIndex = Math.round(rnd.nextDouble(0.0, 11.0) * 10.0) / 10.0; // index
        LocalDateTime timestamp = LocalDateTime.now();

        return new SampleData(
                this.id,
                timestamp,
                co2,
                co,
                no2,
                so2,
                pm25,
                pm10,
                humidity,
                temperature,
                noiseDb,
                uvIndex
        );
    }


    public static class Mains {
        public static class main1 {
            public static void main(String[] args) throws UnknownHostException {
                new Sensor("SENSOR-001", "location1", InetAddress.getByName("localhost"));
            }
        }

        public static class main2 {
            public static void main(String[] args) throws UnknownHostException {
                new Sensor("SENSOR-002", "location1", InetAddress.getByName("localhost"));
            }
        }

        public static class main3 {
            public static void main(String[] args) throws UnknownHostException {
                new Sensor("SENSOR-003", "location2", InetAddress.getByName("localhost"));
            }
        }

        public static class main4 {
            public static void main(String[] args) throws UnknownHostException {
                new Sensor("SENSOR-004", "location1", InetAddress.getByName("127.0.0.14"));
            }
        }
    }
}