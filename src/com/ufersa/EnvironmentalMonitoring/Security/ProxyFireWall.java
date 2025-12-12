package com.ufersa.EnvironmentalMonitoring.Security;

import java.net.*;
import java.nio.charset.StandardCharsets;

public class ProxyFireWall extends BaseFireWall{

    public ProxyFireWall(int port) {
        super(port);
        System.out.println("ProxyFireWall: Inicializado na porta " + port);
        System.out.println("ProxyFireWall: Pronto para encaminhar mensagens");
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
    protected void tcpProcessMessage(Socket socket) {
        System.out.println("\n=== ProxyFireWall: Processando conexão TCP ===");
        System.out.println("Origem: " + socket.getRemoteSocketAddress());

        try {
            // Ler dados da conexão
            byte[] buffer = new byte[8192];
            int bytesRead = socket.getInputStream().read(buffer);

            if (bytesRead <= 0) {
                System.err.println("ProxyFireWall: Nenhum dado recebido");
                System.out.println("===========================================\n");
                return;
            }

            byte[] data = new byte[bytesRead];
            System.arraycopy(buffer, 0, data, 0, bytesRead);

            String message = new String(data, StandardCharsets.UTF_8).trim();
            System.out.println("Tamanho: " + bytesRead + " bytes");

            // Formato esperado: DESTINO_IP:DESTINO_PORTA|PAYLOAD
            String[] parts = message.split("\\|", 2);
            if (parts.length < 2) {
                System.err.println("ProxyFireWall: Formato inválido - esperado: DESTINO_IP:DESTINO_PORTA|PAYLOAD");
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

            // Encaminhar payload para o destino via TCP
            forwardTCPMessage(payload.getBytes(StandardCharsets.UTF_8), destIP, destPort);

            System.out.println("ProxyFireWall: Mensagem TCP encaminhada com sucesso");
            System.out.println("===========================================\n");

        } catch (NumberFormatException e) {
            System.err.println("ProxyFireWall: Porta inválida no cabeçalho: " + e.getMessage());
            System.out.println("===========================================\n");
        } catch (Exception e) {
            System.err.println("ProxyFireWall: Erro ao processar conexão TCP: " + e.getMessage());
            e.printStackTrace();
            System.out.println("===========================================\n");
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
