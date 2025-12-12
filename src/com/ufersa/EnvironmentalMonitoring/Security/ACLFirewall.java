package com.ufersa.EnvironmentalMonitoring.Security;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.Socket;

record Pair(String ip, int port) {}

/**
 * Firewall com Access Control List (ACL)
 * Valida todas as requisições contra uma lista de controle de acesso
 */
public class ACLFirewall extends BaseFireWall {

    private final AccessControlList acl;
    Pair authService = new Pair("localhost", 11000);
    Pair locatorServer = new Pair("localhost", 10000);

    public ACLFirewall(int port) {
        super(port);

        // Inicializar ACL
        this.acl = new AccessControlList();

        // Configurar regras mock/iniciais
        initializeMockData();

        System.out.println("ACLFirewall: Inicializado com ACL");
    }

    /**
     * Inicializar regras mock para testes
     */
    private void initializeMockData() {
        // Regras UDP - permitir localhost enviar para serviços através do firewall
        // Sensores/Clientes podem enviar para qualquer serviço
        acl.addRule("UDP", "127.0.0.1", "127.0.0.1", 8000);   // DataCenter
        acl.addRule("UDP", "127.0.0.1", "127.0.0.1", 9090);   // EdgeServers
        acl.addRule("UDP", "127.0.0.1", "127.0.0.1", 10000);  // LocatorServer
        acl.addRule("UDP", "127.0.0.1", "127.0.0.1", 11000);  // AuthService

        // Permitir IPv6 localhost também
        acl.addRule("UDP", "0:0:0:0:0:0:0:1", "127.0.0.1", 10000);  // LocatorServer
        acl.addRule("UDP", "0:0:0:0:0:0:0:1", "127.0.0.1", 11000);  // AuthService
        acl.addRule("UDP", "0:0:0:0:0:0:0:1", "127.0.0.1", 9090);   // EdgeServers

        // Regras TCP - permitir localhost para todas as portas do sistema
        acl.addRule("TCP", "127.0.0.1", "127.0.0.1", 8000);   // DataCenter
        acl.addRule("TCP", "127.0.0.1", "127.0.0.1", 9090);   // EdgeServers
        acl.addRule("TCP", "127.0.0.1", "127.0.0.1", 11000);  // AuthService

        // Regras RMI - permitir localhost para RMI Registry
        acl.addRule("RMI", "127.0.0.1", "127.0.0.1", 12000);  // RMI Registry

        // Adicionar regras para outros IPs de teste
        acl.addRule("UDP", "192.168.1.100", "127.0.0.1", 10000);
        acl.addRule("TCP", "192.168.1.101", "127.0.0.1", 8000);

        System.out.println("ACLFirewall: Regras mock inicializadas");
        System.out.println("  - UDP rules: " + acl.UDPrules.size());
        System.out.println("  - TCP rules: " + acl.TCPrules.size());
        System.out.println("  - RMI rules: " + acl.RMIrules.size());
    }

    @Override
    protected void udpProcessMessage(byte[] data, InetAddress address, int port) {
        System.out.println("\n=== ACLFirewall: Processando mensagem UDP ===");
        System.out.println("Origem: " + address.getHostAddress() + ":" + port);
        System.out.println("Tamanho: " + data.length + " bytes");

        try {
            // Extrair mensagem
            String message = new String(data, java.nio.charset.StandardCharsets.UTF_8).trim();

            // Formato esperado: DESTINO_IP:DESTINO_PORTA|PAYLOAD
            String[] parts = message.split("\\|", 2);
            if (parts.length < 2) {
                System.err.println("ACLFirewall: Formato inválido - esperado: DESTINO_IP:DESTINO_PORTA|PAYLOAD");
                System.out.println("============================================\n");
                return;
            }

            String headerDestination = parts[0];
            String payload = parts[1];

            // Parse do destino
            String[] destParts = headerDestination.split(":");
            if (destParts.length < 2) {
                System.err.println("ACLFirewall: Formato de destino inválido - esperado: IP:PORTA");
                System.out.println("============================================\n");
                return;
            }

            String destIP = destParts[0];
            int destPort = Integer.parseInt(destParts[1]);

            System.out.println("Destino extraído do cabeçalho: " + destIP + ":" + destPort);
            System.out.println("Payload: " + payload);

            // Validar contra ACL
            String sourceIP = address.getHostAddress();

            if (!acl.isAllowed("UDP", sourceIP, destIP, destPort)) {
                System.out.println("ACLFirewall: ACESSO NEGADO - UDP de " + sourceIP + " para " + destIP + ":" + destPort);
                System.out.println("============================================\n");
                return;
            }

            System.out.println("ACLFirewall: ACESSO PERMITIDO - UDP de " + sourceIP + " para " + destIP + ":" + destPort);

            // Rotear mensagem baseado no destino
            routeUDPMessage(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8), destIP, destPort, address, port);

            System.out.println("============================================\n");

        } catch (Exception e) {
            System.err.println("ACLFirewall: Erro ao processar mensagem UDP: " + e.getMessage());
            e.printStackTrace();
            System.out.println("============================================\n");
        }
    }

    /**
     * Roteia mensagem UDP para o destino correto
     */
    private void routeUDPMessage(byte[] payload, String destIP, int destPort, InetAddress sourceAddress, int sourcePort) {
        try {
            // Verificar se é um serviço conhecido
            boolean isKnownService = false;

            // Verificar se é AuthService
            if (destPort == authService.port()) {
                System.out.println("ACLFirewall: Roteando para AuthService (" + destIP + ":" + destPort + ")");
                isKnownService = true;
                forwardUDPToService(payload, destIP, destPort, sourceAddress, sourcePort);
            }
            // Verificar se é LocatorServer
            else if (destPort == locatorServer.port()) {
                System.out.println("ACLFirewall: Roteando para LocatorServer (" + destIP + ":" + destPort + ")");
                isKnownService = true;
                forwardUDPToService(payload, destIP, destPort, sourceAddress, sourcePort);
            }

            // Se não for serviço conhecido, encaminhar para ProxyFireWall
            if (!isKnownService) {
                System.out.println("ACLFirewall: Destino não é serviço conhecido, encaminhando para PROXY");
                forwardUDPToProxy(payload, destIP, destPort);
            }

        } catch (Exception e) {
            System.err.println("ACLFirewall: Erro ao rotear mensagem: " + e.getMessage());
            e.printStackTrace();
        }
    }

    /**
     * Encaminha mensagem UDP para o ProxyFireWall
     */
    private void forwardUDPToProxy(byte[] payload, String destIP, int destPort) {
        try {
            // Reconstituir mensagem com cabeçalho de roteamento: DESTINO_IP:DESTINO_PORTA|PAYLOAD
            String messageWithHeader = destIP + ":" + destPort + "|" + new String(payload, java.nio.charset.StandardCharsets.UTF_8);
            byte[] messageBytes = messageWithHeader.getBytes(java.nio.charset.StandardCharsets.UTF_8);

            // Enviar para ProxyFireWall (porta 9000)
            InetAddress proxyAddress = InetAddress.getByName("localhost");
            int proxyPort = 9000;

            DatagramSocket socket = new DatagramSocket();
            DatagramPacket packet = new DatagramPacket(
                messageBytes,
                messageBytes.length,
                proxyAddress,
                proxyPort
            );

            socket.send(packet);
            socket.close();

            System.out.println("ACLFirewall: Mensagem encaminhada para ProxyFireWall (localhost:9000)");
            System.out.println("  -> ProxyFireWall irá encaminhar para: " + destIP + ":" + destPort);

        } catch (Exception e) {
            System.err.println("ACLFirewall: Erro ao encaminhar para ProxyFireWall: " + e.getMessage());
            e.printStackTrace();
        }
    }

    /**
     * Encaminha mensagem UDP para um serviço
     */
    private void forwardUDPToService(byte[] payload, String destIP, int destPort, InetAddress sourceAddress, int sourcePort) {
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

            DatagramPacket response = new DatagramPacket(new byte[1024], 1024);
            socket.receive(response);
            System.out.println("ACLFirewall: Resposta recebida do serviço: " +
                               new String(response.getData(), 0, response.getLength(), java.nio.charset.StandardCharsets.UTF_8));
            socket.send(new DatagramPacket(
                response.getData(),
                response.getLength(),
                sourceAddress,
                sourcePort
            ));

            socket.close();

            System.out.println("ACLFirewall: Mensagem encaminhada com sucesso para " + destIP + ":" + destPort);

        } catch (Exception e) {
            System.err.println("ACLFirewall: Erro ao encaminhar mensagem: " + e.getMessage());
            e.printStackTrace();
        }
    }

    @Override
    protected void tcpProcessMessage(Socket socket) {
        InetAddress address = socket.getInetAddress();
        int port = socket.getLocalPort(); // Porta local (destino)

        System.out.println("\n=== ACLFirewall: Processando conexão TCP ===");
        System.out.println("Origem: " + address.getHostAddress() + ":" + socket.getPort());
        System.out.println("Destino: localhost:" + port);

        // Validar contra ACL
        String sourceIP = address.getHostAddress();
        String destIP = "127.0.0.1";

        if (!acl.isAllowed("TCP", sourceIP, destIP, port)) {
            System.out.println("ACLFirewall: ACESSO NEGADO - TCP de " + sourceIP + " para " + destIP + ":" + port);
            System.out.println("============================================\n");

            // Fechar conexão imediatamente
            try {
                socket.close();
            } catch (IOException e) {
                System.err.println("Erro ao fechar socket bloqueado: " + e.getMessage());
            }
            return;
        }

        System.out.println("ACLFirewall: ACESSO PERMITIDO - TCP de " + sourceIP + " para " + destIP + ":" + port);

        // TODO: Implementar lógica de encaminhamento/processamento
        // Por enquanto, apenas registra o acesso

        System.out.println("============================================\n");
    }

    /**
     * Retorna a ACL para manipulação externa
     */
    public AccessControlList getACL() {
        return acl;
    }

    /**
     * Main para testar o ACLFirewall
     */
    public static void main() {
        int port = 8080; // Porta padrão

        ACLFirewall firewall = new ACLFirewall(port);

        // Adicionar shutdown hook
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("\n=== Encerrando ACLFirewall ===");
            AccessControlList aclRef = firewall.getACL();
            System.out.println("Regras carregadas:");
            System.out.println("  - UDP rules: " + aclRef.UDPrules.size());
            System.out.println("  - TCP rules: " + aclRef.TCPrules.size());
            System.out.println("  - RMI rules: " + aclRef.RMIrules.size());
            firewall.stop();
        }));

        System.out.println("\nACLFirewall rodando na porta UDP:" + port + " e TCP:" + (port + 1));
        System.out.println("Pressione Ctrl+C para encerrar\n");
    }
}
