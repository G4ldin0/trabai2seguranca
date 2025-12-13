package com.ufersa.EnvironmentalMonitoring.Edge;

import com.ufersa.EnvironmentalMonitoring.Shared.SampleData;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.Base64;
import java.util.Vector;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public class EdgeServer {
    private final Vector<SampleData> cache;
    private final DatagramSocket receiveSocket;
    private Socket sendSocket;
    private Socket authSocket;
    private BufferedReader authReader; // todo: virar campo local
    private PrintWriter authWriter; // todo: virar campo local
    private final ScheduledExecutorService threadPool;
    private volatile boolean running;
    private boolean connectedToCentralServer = false;
    private final KeyPair rsaKeyPair;
    private final SecretKey aesKey;
    private final InetAddress serverAddress;
    private final int serverPort;
    private final String edgeServerId;
    private boolean registeredInLocator = false;
    private String dataCenterPublicKeyBase64 = null;
    private String dataCenterAddress = null;
    private int dataCenterPort = -1;
    private boolean dataCenterLocated = false;

    public EdgeServer(String id, InetAddress addr, int port) {
        try {
            this.edgeServerId = id;
            this.serverAddress = addr;
            this.serverPort = port;
            receiveSocket = new DatagramSocket(port, addr);
            sendSocket = null;
            cache = new Vector<>();
            threadPool = Executors.newScheduledThreadPool(10);
            running = true;

            // Gerar par de chaves RSA
            rsaKeyPair = generateRSAKeyPair();
            System.out.println("Par de chaves RSA gerado com sucesso.");

            // Gerar chave AES para comunicação com DataCenter
            aesKey = generateAESKey();
            System.out.println("Chave AES gerada com sucesso.");

            System.out.println("EdgeServer iniciado na porta " + port);

            connectToauthService();
            registerInLocator();
            locateDataCenter();
            threadPool.scheduleAtFixedRate(this::locateDataCenter, 5, 5, TimeUnit.SECONDS);
            threadPool.scheduleAtFixedRate(this::connectToCentralServer, 0, 5, TimeUnit.SECONDS);
            threadPool.scheduleAtFixedRate(this::connectToauthService, 0, 5, TimeUnit.SECONDS);
            threadPool.scheduleAtFixedRate(this::syncCache, 0, 30, TimeUnit.SECONDS);
            loop();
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

    private SecretKey generateAESKey() {
        try {
            javax.crypto.KeyGenerator keyGen = javax.crypto.KeyGenerator.getInstance("AES");
            keyGen.init(256);
            return keyGen.generateKey();
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("Erro ao gerar chave AES", e);
        }
    }

    private void registerInLocator() {
        if (registeredInLocator) {
            return;
        }

        try (DatagramSocket locatorSocket = new DatagramSocket()) {
//            locatorSocket.setSoTimeout(5000);

            // Codificar chave pública em Base64
            String publicKeyBase64 = Base64.getEncoder().encodeToString(rsaKeyPair.getPublic().getEncoded());

            // Formato: register <id> <endereço> <porta> <chave_pública_base64>
            String message = String.format("register %s %s %d %s",
                edgeServerId,
                serverAddress.getHostAddress(),
                serverPort,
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
                System.out.println("EdgeServer registrado com sucesso no LocatorServer.");
            } else {
                System.err.println("Falha ao registrar no LocatorServer: " + response);
            }

        } catch (IOException e) {
            System.err.println("Erro ao registrar no LocatorServer: " + e.getMessage());
        }
    }

    private void locateDataCenter() {
        if (dataCenterLocated) {
            return;
        }

        try (DatagramSocket locatorSocket = new DatagramSocket()) {
            locatorSocket.setSoTimeout(5000);

            String message = "locate datacenter";
            byte[] sendData = message.getBytes();
            DatagramPacket sendPacket = new DatagramPacket(
                sendData,
                sendData.length,
                InetAddress.getByName("localhost"),
                10000
            );

            locatorSocket.send(sendPacket);

            byte[] receiveData = new byte[4096];
            DatagramPacket receivePacket = new DatagramPacket(receiveData, receiveData.length);
            locatorSocket.receive(receivePacket);

            String response = new String(receivePacket.getData(), 0, receivePacket.getLength());

            if (response.equals("not_found")) {
                System.err.println("DataCenter não encontrado no LocatorServer.");
                return;
            }

            // Formato: <endereço> <porta> <chave_pública_base64>
            String[] parts = response.split(" ", 3);
            if (parts.length < 3) {
                System.err.println("Resposta inválida do LocatorServer para DataCenter.");
                return;
            }

            dataCenterAddress = parts[0];
            dataCenterPort = Integer.parseInt(parts[1]);
            dataCenterPublicKeyBase64 = parts[2];
            dataCenterLocated = true;

            System.out.println("DataCenter localizado: " + dataCenterAddress + ":" + dataCenterPort);

        } catch (IOException e) {
            System.err.println("Erro ao localizar DataCenter: " + e.getMessage());
        }
    }

    private void connectToauthService(){
        if (authSocket == null){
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
                    System.err.println("Falha ao estabelecer proxy com AuthService: " + response);
                    authSocket.close();
                    authSocket = null;
                    authWriter = null;
                    authReader = null;
                    return;
                }

                System.out.println("Conectado ao AuthService via ProxyFireWall.");
            } catch (IOException e) {
                authSocket = null;
                authWriter = null;
                authReader = null;
                System.err.println("Falha ao conectar ao ProxyFireWall para AuthService: " + e.getMessage());
            }
        }
    }

    private void connectToCentralServer() {
        if (connectedToCentralServer) {
            return;
        }

        if (!dataCenterLocated) {
            return; // Aguardar localização do DataCenter
        }

        if (sendSocket == null){
            try {
                sendSocket = new Socket();
                sendSocket.connect(new InetSocketAddress(dataCenterAddress, dataCenterPort), 4900);
                connectedToCentralServer = true;
                System.out.println("Conectado ao servidor central em " + dataCenterAddress + ":" + dataCenterPort);
            } catch (IOException e) {
                sendSocket = null;
                System.err.println("Falha ao conectar ao servidor central: " + e.getMessage());
            }
        }
    }

    private void loop() {
        DatagramPacket packet = new DatagramPacket(new byte[2048], 2048);
        while (running) {
            try {

                receiveSocket.receive(packet);

                threadPool.submit(() -> processMessage(packet.getData()));

            } catch (IOException e) {
                if (running) {
                    System.err.println("Erro ao receber mensagem: " + e.getMessage());
                }
            }
        }
    }

    private void processMessage(byte[] data) {
        try {
            // Formato da mensagem: <cabeçalho_RSA_criptografado_base64>|<dados_AES_criptografados_base64>
            String message = new String(data, StandardCharsets.UTF_8).trim();
            String[] parts = message.split("\\|", 2);

            if (parts.length < 2) {
                System.err.println("Formato de mensagem inválido");
                return;
            }

            String encryptedHeaderBase64 = parts[0];
            String encryptedDataBase64 = parts[1];

            // Descriptografar cabeçalho com RSA usando chave privada
            Cipher rsaCipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
            rsaCipher.init(Cipher.DECRYPT_MODE, rsaKeyPair.getPrivate());
            byte[] encryptedHeader = Base64.getDecoder().decode(encryptedHeaderBase64);
            byte[] decryptedHeader = rsaCipher.doFinal(encryptedHeader);
            String header = new String(decryptedHeader, StandardCharsets.UTF_8);

            // Parse do cabeçalho: token|chave_aes_base64|iv_base64|algoritmo|tamanho
            String[] headerParts = header.split("\\|");
            if (headerParts.length < 5) {
                System.err.println("Formato de cabeçalho inválido");
                return;
            }

            String token = headerParts[0];
            String aesKeyBase64 = headerParts[1];
            String ivBase64 = headerParts[2];
            // String algorithm = headerParts[3]; // não usado no momento
            // String keySize = headerParts[4]; // não usado no momento

            // Validar token
            authWriter.println(token);
            authWriter.flush();
            String authResponse = authReader.readLine();
            if (!authResponse.equals("valid")) {
                System.err.println("Token de autenticação inválido: " + token);
                return;
            }

            // Reconstruir chave AES e IV
            byte[] aesKeyBytes = Base64.getDecoder().decode(aesKeyBase64);
            SecretKey aesKey = new SecretKeySpec(aesKeyBytes, "AES");
            byte[] iv = Base64.getDecoder().decode(ivBase64);

            // Descriptografar dados com AES/CBC
            Cipher aesCipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            aesCipher.init(Cipher.DECRYPT_MODE, aesKey, new IvParameterSpec(iv));
            byte[] encryptedData = Base64.getDecoder().decode(encryptedDataBase64);
            byte[] decryptedData = aesCipher.doFinal(encryptedData);
            String dataStr = new String(decryptedData, StandardCharsets.UTF_8);

            // Processar dados descriptografados
            SampleData sampleData = SampleData.fromString(dataStr);

            System.out.println("=== MENSAGEM RECEBIDA E DESCRIPTOGRAFADA ===");
            System.out.println("Thread: " + Thread.currentThread().getName());
            System.out.println("Tamanho: " + data.length + " bytes");
            System.out.println("Conteúdo: " + dataStr);
            System.out.println("Timestamp: " + java.time.LocalDateTime.now());
            System.out.println("===========================================\n");

            // TODO: sistema de monitoramento dos ultimos dados recebidos e alertas para casos extremos
            cache.add(sampleData);

        } catch (Exception e) {
            System.err.println("Erro ao processar mensagem: " + e.getMessage());
            System.err.println("Thread: " + Thread.currentThread().getName());
            System.err.println("Causa: " + e.getClass().getSimpleName());
            e.printStackTrace();
        }
    }


    private void syncCache(){
        if (cache.isEmpty()) {
            return;
        }
        if (!connectedToCentralServer) {
            System.err.println("Não foi possível sincronizar cache: conexão com o servidor central perdida.");
            return;
        }

        if (dataCenterPublicKeyBase64 == null) {
            System.err.println("Não foi possível sincronizar cache: chave pública do DataCenter não disponível.");
            return;
        }

        try {
            // NÃO usar try-with-resources aqui para não fechar o socket!
            java.io.DataOutputStream outputStream = new java.io.DataOutputStream(sendSocket.getOutputStream());

            synchronized (cache) {
                // Gerar IV aleatório para AES
                byte[] iv = new byte[16];
                SecureRandom random = new SecureRandom();
                random.nextBytes(iv);

                // Preparar cabeçalho criptografado
                String encryptedHeader = createEncryptedHeader(iv);

                // Enviar tamanho do cabeçalho + cabeçalho
                outputStream.writeInt(encryptedHeader.length());
                outputStream.writeBytes(encryptedHeader);

                // Enviar número de registros
                outputStream.writeInt(cache.size());

                // Enviar dados criptografados com AES
                Cipher aesCipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
                aesCipher.init(Cipher.ENCRYPT_MODE, aesKey, new IvParameterSpec(iv));

                for (SampleData data : cache) {
                    byte[] encryptedData = aesCipher.doFinal(data.toString().getBytes(StandardCharsets.UTF_8));
                    String encryptedDataBase64 = Base64.getEncoder().encodeToString(encryptedData);

                    // Enviar tamanho de cada registro + registro
                    outputStream.writeInt(encryptedDataBase64.length());
                    outputStream.writeBytes(encryptedDataBase64);
                }

                outputStream.flush();
                cache.clear();
            }
            System.out.println("Cache sincronizado com o servidor central.");
        } catch (Exception e) {
            System.err.println("Erro ao sincronizar cache: " + e.getMessage());
            e.printStackTrace();
            // Marcar conexão como perdida para tentar reconectar
            connectedToCentralServer = false;
            if (sendSocket != null && !sendSocket.isClosed()) {
                try {
                    sendSocket.close();
                } catch (IOException ioException) {
                    // Ignorar erro ao fechar
                }
            }
            sendSocket = null;
        }
    }

    private String createEncryptedHeader(byte[] iv) throws Exception {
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

    // parar o servidor de forma elegante
    public void stop() {
        running = false;

        if (receiveSocket != null && !receiveSocket.isClosed()) {
            receiveSocket.close();
        }

        if (sendSocket != null && !sendSocket.isClosed()) {
            try {
                sendSocket.close();
            } catch (IOException e) {
                System.err.println("Erro ao fechar o socket de envio: " + e.getMessage());
            }
        }

        if (authSocket != null && !authSocket.isClosed()) {
            try {
                authSocket.close();
            } catch (IOException e) {
                System.err.println("Erro ao fechar o socket de autenticação: " + e.getMessage());
            }
        }

        if (threadPool != null && !threadPool.isShutdown()) {
            threadPool.shutdown();
            try {
                if (!threadPool.awaitTermination(10, TimeUnit.SECONDS)) {
                    threadPool.shutdownNow();
                }
            } catch (InterruptedException e) {
                threadPool.shutdownNow();
            }
        }

        System.out.println("EdgeServer parado.");
    }


    public static class Mains{
        public static class Main1{
            public static void main(String[] args) {
                EdgeServer server = null;
                try {
                    server = new EdgeServer("location1", InetAddress.getByName("127.0.0.1"), 9090);
                } catch (UnknownHostException e) {
                    throw new RuntimeException(e);
                }

                Runtime.getRuntime().addShutdownHook(new Thread(server::stop));
            }
        }
        public static class Main2{
            public static void main(String[] args) {
                EdgeServer server = null;
                try {
                    server = new EdgeServer("location2", InetAddress.getByName("127.0.0.2"), 9090);
                } catch (UnknownHostException e) {
                    throw new RuntimeException(e);
                }

                Runtime.getRuntime().addShutdownHook(new Thread(server::stop));
            }
        }
        public static class Main3{
            public static void main(String[] args) {
                EdgeServer server = null;
                try {
                    server = new EdgeServer("location3", InetAddress.getByName("127.0.0.3"), 9090);
                } catch (UnknownHostException e) {
                    throw new RuntimeException(e);
                }

                Runtime.getRuntime().addShutdownHook(new Thread(server::stop));
            }
        }
    }

}
