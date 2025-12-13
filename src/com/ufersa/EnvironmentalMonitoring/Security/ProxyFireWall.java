package com.ufersa.EnvironmentalMonitoring.Security;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;

public class ProxyFireWall extends BaseFireWall{

    public ProxyFireWall(int port) {
        super(port);

        System.out.println("ProxyFireWall: Inicializado na porta " + port);
        System.out.println("ProxyFireWall: Pronto para encaminhar mensagens");
        System.out.println("ProxyFireWall: Sistema de proxy TCP bidirecional ativado");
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

        ProxyFireWall proxy = new ProxyFireWall(port);

        // Adicionar shutdown hook
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("\n=== Encerrando ProxyFireWall ===");
            proxy.stop();
        }));

        System.out.println("\nProxyFireWall rodando:");
        System.out.println("  - UDP: porta " + port);
        System.out.println("  - TCP: porta " + (port + 1));
        System.out.println("Pressione Ctrl+C para encerrar\n");
    }
}
