package com.ufersa.EnvironmentalMonitoring.Server;

import com.ufersa.EnvironmentalMonitoring.Shared.SampleData;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.server.RemoteServer;
import java.rmi.server.ServerNotActiveException;
import java.rmi.server.UnicastRemoteObject;
import java.security.*;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.Vector;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public class DataCenter implements DataCenterInterface{
    private final ScheduledExecutorService threadPool;
    private final Vector<SampleData> database;
    private final ServerSocket serversocket;
    private final KeyPair rsaKeyPair;
    private boolean registeredInLocator = false;
    private Socket authSocket;
    private BufferedReader authReader;
    private PrintWriter authWriter;

    public DataCenter(){
        database = new Vector<>();
        threadPool = Executors.newScheduledThreadPool(10);

        try {
            serversocket = new ServerSocket(8000, 0, InetAddress.getByName("localhost"));

            // Gerar par de chaves RSA
            rsaKeyPair = generateRSAKeyPair();
            System.out.println("Par de chaves RSA gerado com sucesso no DataCenter.");

            // Registrar no LocatorServer
            registerInLocator();

            // Conectar ao AuthService
            connectToAuthService();
            threadPool.scheduleAtFixedRate(this::connectToAuthService, 0, 5, java.util.concurrent.TimeUnit.SECONDS);

            threadPool.submit(this::loop);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

    }

    private KeyPair generateRSAKeyPair() {
        try {
            KeyPairGenerator keyGen = KeyPairGenerator.getInstance("RSA");
            keyGen.initialize(2048);
            return keyGen.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("Erro ao gerar par de chaves RSA", e);
        }
    }

    private void connectToAuthService() {
        if (authSocket == null) {
            try {
                // Conectar ao ProxyFireWall (porta 9001 TCP) ao invés de diretamente ao AuthService
                authSocket = new Socket();
                authSocket.connect(new InetSocketAddress("localhost", 9001), 4900);

                authWriter = new PrintWriter(new OutputStreamWriter(authSocket.getOutputStream()), true);
                authReader = new BufferedReader(new InputStreamReader(authSocket.getInputStream()));

                // Enviar comando CONNECT para estabelecer proxy com AuthService
                authWriter.println("CONNECT:localhost:11000");

                // Aguardar confirmação do proxy
                String response = authReader.readLine();
                if (response == null || !response.equals("CONNECTED")) {
                    System.err.println("DataCenter: Falha ao estabelecer proxy com AuthService: " + response);
                    authSocket.close();
                    authSocket = null;
                    authWriter = null;
                    authReader = null;
                    return;
                }

                System.out.println("DataCenter conectado ao AuthService via ProxyFireWall.");
            } catch (IOException e) {
                authSocket = null;
                authWriter = null;
                authReader = null;
                System.err.println("DataCenter: Falha ao conectar ao ProxyFireWall para AuthService: " + e.getMessage());
            }
        }
    }

    private void registerInLocator() {
        if (registeredInLocator) {
            return;
        }

        try (DatagramSocket locatorSocket = new DatagramSocket()) {
            // Codificar chave pública em Base64
            String publicKeyBase64 = Base64.getEncoder().encodeToString(rsaKeyPair.getPublic().getEncoded());

            // Formato: register datacenter <endereço> <porta> <chave_pública_base64>
            String message = String.format("register datacenter %s %d %s",
                serversocket.getInetAddress().getHostAddress(),
                serversocket.getLocalPort(),
                publicKeyBase64);

            byte[] sendData = message.getBytes();
            DatagramPacket sendPacket = new DatagramPacket(
                sendData,
                sendData.length,
                InetAddress.getByName("localhost"),
                10000
            );

            locatorSocket.send(sendPacket);
            System.out.println("Registro enviado ao LocatorServer.");

            // Aguardar resposta
            byte[] receiveData = new byte[256];
            DatagramPacket receivePacket = new DatagramPacket(receiveData, receiveData.length);
            locatorSocket.receive(receivePacket);

            String response = new String(receivePacket.getData(), 0, receivePacket.getLength());
            if (response.equals("registered")) {
                registeredInLocator = true;
                System.out.println("DataCenter registrado com sucesso no LocatorServer.");
            } else {
                System.err.println("Falha ao registrar no LocatorServer: " + response);
            }

        } catch (IOException e) {
            System.err.println("Erro ao registrar no LocatorServer: " + e.getMessage());
        }
    }

    private void loop(){
        while (!serversocket.isClosed()){
            try {
                Socket socket = serversocket.accept();
                threadPool.submit(() -> processConnection(socket));
            } catch (IOException e) {
                System.err.println(STR."Erro ao aceitar conexão: \{e.getMessage()}");
            }
        }
    }

    private void processConnection(Socket socket){
        System.out.println("=== NOVA CONEXÃO ACEITA ===");
        System.out.println("Cliente: " + socket.getRemoteSocketAddress());
        System.out.println("===========================\n");

        try {
            // NÃO usar try-with-resources para manter a conexão aberta!
            java.io.DataInputStream inputStream = new java.io.DataInputStream(socket.getInputStream());

            // Loop para processar múltiplos lotes de dados na mesma conexão
            while (!socket.isClosed()) {
                try {
                    // Ler tamanho do cabeçalho
                    int headerLength = inputStream.readInt();

                    // Ler cabeçalho criptografado com RSA
                    byte[] headerBytes = new byte[headerLength];
                    inputStream.readFully(headerBytes);
                    String encryptedHeaderLine = new String(headerBytes, StandardCharsets.UTF_8);

                    // Descriptografar cabeçalho com RSA usando chave privada
                    Cipher rsaCipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
                    rsaCipher.init(Cipher.DECRYPT_MODE, rsaKeyPair.getPrivate());
                    byte[] encryptedHeader = Base64.getDecoder().decode(encryptedHeaderLine);
                    byte[] decryptedHeader = rsaCipher.doFinal(encryptedHeader);
                    String header = new String(decryptedHeader, StandardCharsets.UTF_8);

                    // Parse do cabeçalho: chave_aes_base64|iv_base64|algoritmo|tamanho
                    String[] headerParts = header.split("\\|");
                    if (headerParts.length < 4) {
                        System.err.println("Formato de cabeçalho inválido: " + header);
                        break;
                    }

                    String aesKeyBase64 = headerParts[0];
                    String ivBase64 = headerParts[1];
                    // String algorithm = headerParts[2]; // não usado no momento
                    // String keySize = headerParts[3]; // não usado no momento

                    // Reconstruir chave AES e IV
                    byte[] aesKeyBytes = Base64.getDecoder().decode(aesKeyBase64);
                    SecretKey aesKey = new SecretKeySpec(aesKeyBytes, "AES");
                    byte[] iv = Base64.getDecoder().decode(ivBase64);

                    // Preparar cipher AES para descriptografar dados
                    Cipher aesCipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
                    aesCipher.init(Cipher.DECRYPT_MODE, aesKey, new IvParameterSpec(iv));

                    System.out.println("=== LOTE DE DADOS RECEBIDO ===");
                    System.out.println("Cliente: " + socket.getRemoteSocketAddress());
                    System.out.println("Cabeçalho descriptografado com sucesso.");

                    // Ler número de registros
                    int numRecords = inputStream.readInt();
                    System.out.println("Número de registros a receber: " + numRecords);

                    // Ler e descriptografar registros
                    int count = 0;
                    for (int i = 0; i < numRecords; i++) {
                        try {
                            // Ler tamanho do registro
                            int recordLength = inputStream.readInt();

                            // Ler registro criptografado
                            byte[] recordBytes = new byte[recordLength];
                            inputStream.readFully(recordBytes);
                            String encryptedDataBase64 = new String(recordBytes, StandardCharsets.UTF_8);

                            // Descriptografar dados com AES
                            byte[] encryptedData = Base64.getDecoder().decode(encryptedDataBase64);
                            byte[] decryptedData = aesCipher.doFinal(encryptedData);
                            String dataStr = new String(decryptedData, StandardCharsets.UTF_8);

                            // Processar dados descriptografados
                            SampleData data = SampleData.fromString(dataStr);
                            database.add(data);
                            count++;
                            System.out.println("Dados recebidos e armazenados: " + data);
                        } catch (Exception e) {
                            System.err.println("Erro ao descriptografar registro " + i + ": " + e.getMessage());
                        }
                    }

                    System.out.println("Total de dados recebidos neste lote: " + count + "/" + numRecords);
                    System.out.println("===============================\n");

                } catch (java.io.EOFException e) {
                    // Cliente fechou a conexão normalmente
                    System.out.println("Cliente " + socket.getRemoteSocketAddress() + " encerrou a conexão.");
                    break;
                } catch (Exception e) {
                    System.err.println("Erro ao processar lote de dados: " + e.getMessage());
                    break;
                }
            }

        } catch (Exception e) {
            System.err.println("Erro ao processar conexão: " + e.getMessage());
            e.printStackTrace();
        } finally {
            // Fechar o socket apenas quando a conexão for realmente encerrada
            try {
                if (!socket.isClosed()) {
                    socket.close();
                }
                System.out.println("=== CONEXÃO ENCERRADA ===");
                System.out.println("Cliente: " + socket.getRemoteSocketAddress());
                System.out.println("=========================\n");
            } catch (IOException e) {
                System.err.println("Erro ao fechar socket: " + e.getMessage());
            }
        }
    }

    @Override
    public String generateReport(String encryptedHeader, String encryptedToken, String encryptedSensorId, String encryptedStartDate, String encryptedEndDate) {

        System.out.println("\n=== GERANDO RELATÓRIO (CRIPTOGRAFADO) ===");

        try {
            // Descriptografar cabeçalho com RSA usando chave privada
            Cipher rsaCipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
            rsaCipher.init(Cipher.DECRYPT_MODE, rsaKeyPair.getPrivate());
            byte[] encryptedHeaderBytes = Base64.getDecoder().decode(encryptedHeader);
            byte[] decryptedHeaderBytes = rsaCipher.doFinal(encryptedHeaderBytes);
            String header = new String(decryptedHeaderBytes, StandardCharsets.UTF_8);

            System.out.println("Cabeçalho descriptografado com sucesso.");

            // Parse do cabeçalho: chave_aes_base64|iv_base64|algoritmo|tamanho
            String[] headerParts = header.split("\\|");
            if (headerParts.length < 4) {
                System.err.println("Formato de cabeçalho inválido: " + header);
                return "Erro: Formato de cabeçalho inválido.";
            }

            String aesKeyBase64 = headerParts[0];
            String ivBase64 = headerParts[1];
            // String algorithm = headerParts[2]; // não usado no momento
            // String keySize = headerParts[3]; // não usado no momento

            // Reconstruir chave AES e IV
            byte[] aesKeyBytes = Base64.getDecoder().decode(aesKeyBase64);
            SecretKey aesKey = new SecretKeySpec(aesKeyBytes, "AES");
            byte[] iv = Base64.getDecoder().decode(ivBase64);

            // Preparar cipher AES para descriptografar parâmetros
            Cipher aesCipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            aesCipher.init(Cipher.DECRYPT_MODE, aesKey, new IvParameterSpec(iv));

            // Descriptografar cada parâmetro (incluindo token!)
            String token = decryptWithAES(encryptedToken, aesCipher);
            String sensorId = decryptWithAES(encryptedSensorId, aesCipher);
            String startDate = decryptWithAES(encryptedStartDate, aesCipher);
            String endDate = decryptWithAES(encryptedEndDate, aesCipher);

            System.out.println("Parâmetros descriptografados:");
            System.out.println("  Token: " + token);
            System.out.println("  SensorId: " + sensorId);
            System.out.println("  StartDate: " + startDate);
            System.out.println("  EndDate: " + endDate);
            System.out.println("  Total de dados no banco: " + database.size());

            // Validar token JWT
            if (!validateToken(token)) {
                System.err.println("Token de autenticação inválido ou expirado!");
                return "Erro: Token de autenticação inválido ou expirado.";
            }
            System.out.println("Token validado com sucesso!");

            StringBuilder report = new StringBuilder();
            report.append("Relatório para Sensor ID: ").append(sensorId)
                  .append(" de ").append(startDate).append(" até ").append(endDate).append("\n\n");

            int matchCount = 0;
            LocalDateTime start = LocalDateTime.parse(startDate);
            LocalDateTime end = LocalDateTime.parse(endDate);

            for (SampleData data : database) {
                if (data.sensorId().equals(sensorId)) {
                    if (!data.timestamp().isBefore(start) && !data.timestamp().isAfter(end)) {
                        report.append(data).append("\n");
                        matchCount++;
                    }
                }
            }

            System.out.println("Total de registros encontrados: " + matchCount);
            System.out.println("==========================================\n");

            if (matchCount == 0) {
                report.append("Nenhum dado encontrado para os critérios especificados.\n");
            }

            return report.toString();

        } catch (Exception e) {
            System.err.println("Erro ao descriptografar requisição: " + e.getMessage());
            e.printStackTrace();
            return "Erro ao processar requisição criptografada: " + e.getMessage();
        }
    }

    private String decryptWithAES(String encryptedData, Cipher aesCipher) throws Exception {
        byte[] encryptedBytes = Base64.getDecoder().decode(encryptedData);
        byte[] decryptedBytes = aesCipher.doFinal(encryptedBytes);
        return new String(decryptedBytes, StandardCharsets.UTF_8);
    }

    private boolean validateToken(String token) {
        if (authWriter == null || authReader == null) {
            System.err.println("Conexão com AuthService não disponível para validação.");
            return false;
        }

        try {
            authWriter.println(token);
            authWriter.flush();
            String authResponse = authReader.readLine();
            return authResponse != null && authResponse.equals("valid");
        } catch (IOException e) {
            System.err.println("Erro ao validar token: " + e.getMessage());
            // Marcar conexão como perdida para reconectar
            authSocket = null;
            return false;
        }
    }

    public static void main(String[] args) {
        try {
            DataCenter dataCenter = new DataCenter();
            DataCenterInterface sklt = (DataCenterInterface) UnicastRemoteObject.exportObject(dataCenter, 12000);
            LocateRegistry.createRegistry(12000);
            LocateRegistry.getRegistry(12000).rebind("DataCenter", sklt);
        } catch (RemoteException e) {
            throw new RuntimeException(e);
        }

    }
}
