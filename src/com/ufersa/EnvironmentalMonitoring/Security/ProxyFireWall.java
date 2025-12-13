package com.ufersa.EnvironmentalMonitoring.Security;

import com.ufersa.EnvironmentalMonitoring.Server.DataCenterInterface;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.rmi.Naming;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.server.UnicastRemoteObject;

public class ProxyFireWall extends BaseFireWall implements DataCenterInterface {

    private DataCenterInterface dataCenterStub;
    private final java.util.concurrent.ScheduledExecutorService reconnectionExecutor;
    private final java.io.BufferedWriter logWriter;

    public ProxyFireWall(int port) {
        super(port);

        System.out.println("ProxyFireWall: Inicializado na porta " + port);
        System.out.println("ProxyFireWall: Pronto para encaminhar mensagens");
        System.out.println("ProxyFireWall: Sistema de proxy TCP bidirecional ativado");

        // Inicializar logging
        java.io.BufferedWriter tempWriter = null;
        try {
            java.io.File logFile = new java.io.File("ProxyLogging.txt");
            tempWriter = new java.io.BufferedWriter(new java.io.FileWriter(logFile, true));
            logToFile(tempWriter, "=== ProxyFireWall iniciado em " + java.time.LocalDateTime.now() + " ===");
        } catch (Exception e) {
            System.err.println("ProxyFireWall: Erro ao inicializar arquivo de log: " + e.getMessage());
        }
        this.logWriter = tempWriter;

        // Inicializar executor para reconexão
        reconnectionExecutor = java.util.concurrent.Executors.newScheduledThreadPool(1);

        // Conectar ao DataCenter via RMI e agendar reconexões
        connectToDataCenter();
        scheduleReconnection();
    }

    /**
     * Conecta ao objeto remoto do DataCenter
     */
    private void connectToDataCenter() {
        if (dataCenterStub != null) {
            return; // Já conectado
        }

        try {
            // Localizar o DataCenter no registry (porta 12000)
            dataCenterStub = (DataCenterInterface) Naming.lookup("rmi://localhost:12000/DataCenter");
            System.out.println("ProxyFireWall: Conectado ao DataCenter via RMI");
        } catch (Exception e) {
            System.err.println("ProxyFireWall: Erro ao conectar ao DataCenter: " + e.getMessage());
            dataCenterStub = null;
        }
    }

    /**
     * Agenda tentativas periódicas de reconexão
     */
    private void scheduleReconnection() {
        reconnectionExecutor.scheduleAtFixedRate(() -> {
            if (dataCenterStub == null) {
                System.out.println("ProxyFireWall: Tentando reconectar ao DataCenter...");
                connectToDataCenter();
            }
        }, 5, 5, java.util.concurrent.TimeUnit.SECONDS);
    }

    @Override
    protected void udpProcessMessage(byte[] data, InetAddress address, int port) {
        System.out.println("\n=== ProxyFireWall: Processando mensagem UDP ===");
        System.out.println("Origem: " + address.getHostAddress() + ":" + port);
        System.out.println("Tamanho: " + data.length + " bytes");

        try {
            // Extrair mensagem
            String message = new String(data, StandardCharsets.UTF_8).trim();

            // Formato esperado: DESTINO_IP:DESTINO_PORTA|PAYLOAD
            String[] parts = message.split("\\|", 2);
            if (parts.length < 2) {
                System.err.println("ProxyFireWall: Formato inválido - esperado: DESTINO_IP:DESTINO_PORTA|PAYLOAD");
                System.out.println("ProxyFireWall: Mensagem recebida: " + message.substring(0, Math.min(100, message.length())));
                System.out.println("===========================================\n");
                return;
            }

            String headerDestination = parts[0];
            String payload = parts[1];

            // Parse do destino
            String[] destParts = headerDestination.split(":");
            if (destParts.length < 2) {
                System.err.println("ProxyFireWall: Formato de destino inválido - esperado: IP:PORTA");
                System.out.println("===========================================\n");
                return;
            }

            String destIP = destParts[0];
            int destPort = Integer.parseInt(destParts[1]);

            System.out.println("Destino extraído: " + destIP + ":" + destPort);
            System.out.println("Payload size: " + payload.length() + " bytes");

            // Log básico
            String timestamp = java.time.LocalDateTime.now().toString();
            String logMessage = String.format(
                "[%s] UDP | Origem: %s:%d | Destino: %s:%d | Conteúdo: %s",
                timestamp,
                address.getHostAddress(), port,
                destIP, destPort,
                payload.length() > 100 ? payload.substring(0, 100) + "..." : payload
            );
            logToFile(logMessage);

            // Encaminhar payload para o destino
            forwardUDPMessage(payload.getBytes(StandardCharsets.UTF_8), destIP, destPort);

            System.out.println("ProxyFireWall: Mensagem encaminhada com sucesso");
            System.out.println("===========================================\n");

        } catch (NumberFormatException e) {
            System.err.println("ProxyFireWall: Porta inválida no cabeçalho: " + e.getMessage());
            System.out.println("===========================================\n");
        } catch (Exception e) {
            System.err.println("ProxyFireWall: Erro ao processar mensagem: " + e.getMessage());
            e.printStackTrace();
            System.out.println("===========================================\n");
        }
    }

    @Override
    protected void tcpProcessMessage(Socket serverSocket) {
        System.out.println("\n=== ProxyFireWall: Nova conexão TCP ===");
        System.out.println("Servidor: " + serverSocket.getRemoteSocketAddress());

        Socket serviceSocket = null;
        BufferedReader serverReader = null;
        PrintWriter serverWriter = null;
        BufferedReader serviceReader = null;
        PrintWriter serviceWriter = null;

        try {
            // Configurar streams do servidor
            serverReader = new BufferedReader(new InputStreamReader(serverSocket.getInputStream()));
            serverWriter = new PrintWriter(serverSocket.getOutputStream(), true);

            // Ler primeira mensagem: CONNECT:IP:PORTA
            String firstLine = serverReader.readLine();

            if (firstLine == null || firstLine.trim().isEmpty()) {
                System.err.println("ProxyFireWall: Primeira mensagem vazia");
                return;
            }

            System.out.println("Comando: " + firstLine);

            // Parse CONNECT:IP:PORTA
            if (!firstLine.startsWith("CONNECT:")) {
                System.err.println("ProxyFireWall: Formato inválido - esperado: CONNECT:IP:PORTA");
                return;
            }

            String[] parts = firstLine.split(":");
            if (parts.length < 3) {
                System.err.println("ProxyFireWall: Formato de conexão inválido");
                return;
            }

            String serviceIP = parts[1];
            int servicePort = Integer.parseInt(parts[2]);

            System.out.println("Conectando ao serviço: " + serviceIP + ":" + servicePort);

            // Conectar ao serviço
            serviceSocket = new Socket(serviceIP, servicePort);
            serviceReader = new BufferedReader(new InputStreamReader(serviceSocket.getInputStream()));
            serviceWriter = new PrintWriter(serviceSocket.getOutputStream(), true);

            System.out.println("Conexão estabelecida com serviço!");

            // Enviar CONNECTED para o SERVIDOR (não para o serviço!)
            serverWriter.println("CONNECTED");

            System.out.println("ProxyFireWall: Proxy estabelecido!");
            System.out.println("  Servidor: " + serverSocket.getRemoteSocketAddress());
            System.out.println("  Serviço: " + serviceIP + ":" + servicePort);
            System.out.println("===========================================");

            // Log básico
            String timestamp = java.time.LocalDateTime.now().toString();
            String logMessage = String.format(
                "[%s] TCP | Origem: %s | Destino: %s:%d | Conteúdo: <proxy estabelecido>",
                timestamp,
                serverSocket.getRemoteSocketAddress(),
                serviceIP, servicePort
            );
            logToFile(logMessage);

            // Loop: processar mensagens bidirecionalmente
            final BufferedReader finalServiceReader = serviceReader;
            final PrintWriter finalServerWriter = serverWriter;
            final BufferedReader finalServerReader = serverReader;
            final PrintWriter finalServiceWriter = serviceWriter;

            // Thread para Serviço → Servidor
            Thread serviceToServer = new Thread(() -> {
                try {
                    String line;
                    while ((line = finalServiceReader.readLine()) != null) {
                        System.out.println("ProxyFireWall: Serviço → Servidor | " +
                                         line.substring(0, Math.min(80, line.length())));
                        finalServerWriter.println(line);
                    }
                } catch (IOException e) {
                    System.err.println("ProxyFireWall: Conexão com serviço fechada");
                }
            });
            serviceToServer.start();

            // Loop principal: Servidor → Serviço (bloqueia aqui)
            String line;
            while ((line = finalServerReader.readLine()) != null) {
                System.out.println("ProxyFireWall: Servidor → Serviço | " +
                                 line.substring(0, Math.min(80, line.length())));
                finalServiceWriter.println(line);
            }

            System.out.println("ProxyFireWall: Servidor desconectou");

            // Aguardar thread terminar
            serviceToServer.join(1000);

        } catch (NumberFormatException e) {
            System.err.println("ProxyFireWall: Porta inválida: " + e.getMessage());
        } catch (Exception e) {
            System.err.println("ProxyFireWall: Erro no proxy: " + e.getMessage());
        } finally {
            // Fechar tudo
            closeQuietly(serverReader);
            closeQuietly(serverWriter);
            closeQuietly(serviceReader);
            closeQuietly(serviceWriter);
            closeQuietly(serverSocket);
            closeQuietly(serviceSocket);
            System.out.println("ProxyFireWall: Conexão encerrada\n");
        }
    }

    private void closeQuietly(Closeable closeable) {
        try {
            if (closeable != null) {
                closeable.close();
            }
        } catch (IOException ignored) {}
    }

    /**
     * Escreve mensagem no arquivo de log
     */
    private void logToFile(String message) {
        logToFile(logWriter, message);
    }

    /**
     * Escreve mensagem no arquivo de log usando writer específico
     */
    private void logToFile(java.io.BufferedWriter writer, String message) {
        if (writer != null) {
            try {
                writer.write(message);
                writer.newLine();
                writer.flush();
            } catch (Exception e) {
                System.err.println("Erro ao escrever no log: " + e.getMessage());
            }
        }
    }

    /**
     * Encaminha mensagem UDP para o destino especificado
     */
    private void forwardUDPMessage(byte[] payload, String destIP, int destPort) {
        try {
            InetAddress destAddress = InetAddress.getByName(destIP);
            DatagramSocket socket = new DatagramSocket();

            DatagramPacket packet = new DatagramPacket(
                payload,
                payload.length,
                destAddress,
                destPort
            );

            socket.send(packet);
            socket.close();

            System.out.println("ProxyFireWall: UDP encaminhado para " + destIP + ":" + destPort);

        } catch (Exception e) {
            System.err.println("ProxyFireWall: Erro ao encaminhar UDP: " + e.getMessage());
            e.printStackTrace();
        }
    }

    /**
     * Encaminha mensagem TCP para o destino especificado
     */
    private void forwardTCPMessage(byte[] payload, String destIP, int destPort) {
        try {
            Socket destSocket = new Socket(destIP, destPort);

            destSocket.getOutputStream().write(payload);
            destSocket.getOutputStream().flush();

            destSocket.close();

            System.out.println("ProxyFireWall: TCP encaminhado para " + destIP + ":" + destPort);

        } catch (Exception e) {
            System.err.println("ProxyFireWall: Erro ao encaminhar TCP: " + e.getMessage());
            e.printStackTrace();
        }
    }


    @Override
    public String generateReport(String encryptedHeader, String encryptedToken, String encryptedSensorId, String encryptedStartDate, String encryptedEndDate) throws RemoteException {
        System.out.println("\n=== ProxyFireWall: Encaminhando generateReport para DataCenter ===");

        // Log básico
        String timestamp = java.time.LocalDateTime.now().toString();
        String logMessage = String.format(
            "[%s] RMI | Origem: ACLFirewall | Destino: DataCenter:12000 | Conteúdo: generateReport(sensorId=%s...)",
            timestamp,
            encryptedSensorId != null && encryptedSensorId.length() > 20 ?
                encryptedSensorId.substring(0, 20) : encryptedSensorId
        );
        logToFile(logMessage);

        if (dataCenterStub == null) {
            System.err.println("ProxyFireWall: DataCenter não está conectado!");
            throw new RemoteException("DataCenter não disponível");
        }

        try {
            // Encaminhar chamada para o DataCenter
            String report = dataCenterStub.generateReport(encryptedHeader, encryptedToken, encryptedSensorId, encryptedStartDate, encryptedEndDate);
            System.out.println("ProxyFireWall: Relatório gerado com sucesso pelo DataCenter");
            return report;
        } catch (RemoteException e) {
            System.err.println("ProxyFireWall: Erro ao encaminhar para DataCenter: " + e.getMessage());
            throw e;
        }
    }

    /**
     * Main para executar o ProxyFireWall
     */
    public static void main(String[] args) {
        int port = 9000; // Porta padrão do proxy

        if (args.length > 0) {
            try {
                port = Integer.parseInt(args[0]);
            } catch (NumberFormatException e) {
                System.err.println("Porta inválida. Usando porta padrão: 9000");
            }
        }

        try {
            ProxyFireWall proxy = new ProxyFireWall(port);

            // Exportar como objeto RMI na porta 13000
            DataCenterInterface proxyStub = (DataCenterInterface) UnicastRemoteObject.exportObject(proxy, 13000);
            LocateRegistry.createRegistry(13000);
            LocateRegistry.getRegistry(13000).rebind("ProxyDataCenter", proxyStub);

            System.out.println("ProxyFireWall: Objeto RMI exportado na porta 13000");

            // Adicionar shutdown hook
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                System.out.println("\n=== Encerrando ProxyFireWall ===");

                // Encerrar executor de reconexão
                if (proxy.reconnectionExecutor != null && !proxy.reconnectionExecutor.isShutdown()) {
                    proxy.reconnectionExecutor.shutdown();
                    try {
                        if (!proxy.reconnectionExecutor.awaitTermination(3, java.util.concurrent.TimeUnit.SECONDS)) {
                            proxy.reconnectionExecutor.shutdownNow();
                        }
                    } catch (InterruptedException e) {
                        proxy.reconnectionExecutor.shutdownNow();
                    }
                }

                proxy.stop();
            }));

            System.out.println("\nProxyFireWall rodando:");
            System.out.println("  - UDP: porta " + port);
            System.out.println("  - TCP: porta " + (port + 1));
            System.out.println("  - RMI: porta 13000 (ProxyDataCenter)");
            System.out.println("Pressione Ctrl+C para encerrar\n");

        } catch (Exception e) {
            System.err.println("Erro ao iniciar ProxyFireWall: " + e.getMessage());
            e.printStackTrace();
        }
    }

}
