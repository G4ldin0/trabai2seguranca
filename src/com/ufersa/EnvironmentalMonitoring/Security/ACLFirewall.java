package com.ufersa.EnvironmentalMonitoring.Security;

import com.ufersa.EnvironmentalMonitoring.Server.DataCenterInterface;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.rmi.Naming;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.server.RemoteServer;
import java.rmi.server.UnicastRemoteObject;
import java.time.LocalDateTime;
import java.util.concurrent.Executors;

record Pair(String ip, int port) {}

/**
 * Firewall com Access Control List (ACL)
 * Valida todas as requisições contra uma lista de controle de acesso
 */
public class ACLFirewall extends BaseFireWall implements DataCenterInterface {

    private final AccessControlList acl;
    Pair authService = new Pair("localhost", 11000);
    Pair locatorServer = new Pair("localhost", 10000);

    private DataCenterInterface proxyStub;
    private final java.util.concurrent.ScheduledExecutorService reconnectionExecutor;
    private final java.io.BufferedWriter logWriter;

    public ACLFirewall(int port) {
        super(port);

        // Inicializar ACL
        this.acl = new AccessControlList();

        // Inicializar logging
        java.io.BufferedWriter tempWriter = null;
        try {
            File logFile = new File("ACLLogging.txt");
            tempWriter = new BufferedWriter(new FileWriter(logFile, true));
            logToFile(tempWriter, "=== ACLFirewall iniciado em " + java.time.LocalDateTime.now() + " ===");
        } catch (Exception e) {
            System.err.println("ACLFirewall: Erro ao inicializar arquivo de log: " + e.getMessage());
        }
        this.logWriter = tempWriter;

        // Configurar regras mock/iniciais
        initializeMockData();

        System.out.println("ACLFirewall: Inicializado com ACL");

        // Inicializar executor para reconexão
        reconnectionExecutor = Executors.newScheduledThreadPool(1);

        // Conectar ao ProxyFireWall via RMI e agendar reconexões
        connectToProxyFireWall();
        scheduleReconnection();
    }

    /**
     * Conecta ao objeto remoto do ProxyFireWall
     */
    private void connectToProxyFireWall() {
        if (proxyStub != null) {
            return; // Já conectado
        }

        try {
            // Localizar o ProxyFireWall no registry (porta 13000)
            proxyStub = (DataCenterInterface) Naming.lookup("rmi://localhost:13000/ProxyDataCenter");
            System.out.println("ACLFirewall: Conectado ao ProxyFireWall via RMI");
        } catch (Exception e) {
            System.err.println("ACLFirewall: Erro ao conectar ao ProxyFireWall: " + e.getMessage());
            proxyStub = null;
        }
    }

    /**
     * Agenda tentativas periódicas de reconexão
     */
    private void scheduleReconnection() {
        reconnectionExecutor.scheduleAtFixedRate(() -> {
            if (proxyStub == null) {
                System.out.println("ACLFirewall: Tentando reconectar ao ProxyFireWall...");
                connectToProxyFireWall();
            }
        }, 5, 5, java.util.concurrent.TimeUnit.SECONDS);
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
            String message = new String(data, StandardCharsets.UTF_8).trim();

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
            String timestamp = LocalDateTime.now().toString();
            boolean allowed = acl.isAllowed("UDP", sourceIP, destIP, destPort);

            // Log detalhado
            String logMessage = String.format(
                "[%s] UDP | Origem: %s:%d | Destino: %s:%d | Validação ACL: %s | Conteúdo: %s",
                timestamp,
                sourceIP, port,
                destIP, destPort,
                allowed ? "PERMITIDO" : "NEGADO",
                payload.length() > 100 ? payload.substring(0, 100) + "..." : payload
            );
            logToFile(logMessage);

            if (!allowed) {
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
        String timestamp = java.time.LocalDateTime.now().toString();
        boolean allowed = acl.isAllowed("TCP", sourceIP, destIP, port);

        // Log detalhado
        String logMessage = String.format(
            "[%s] TCP | Origem: %s:%d | Destino: %s:%d | Validação ACL: %s | Conteúdo: <conexão TCP>",
            timestamp,
            sourceIP, socket.getPort(),
            destIP, port,
            allowed ? "PERMITIDO" : "NEGADO"
        );
        logToFile(logMessage);

        if (!allowed) {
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

    @Override
    public String generateReport(String encryptedHeader, String encryptedToken, String encryptedSensorId, String encryptedStartDate, String encryptedEndDate) throws RemoteException {
        System.out.println("\n=== ACLFirewall: Requisição RMI generateReport ===");

        try {
            // Obter IP do cliente RMI
            String clientHost = RemoteServer.getClientHost();
            System.out.println("Cliente RMI: " + clientHost);

            String timestamp = java.time.LocalDateTime.now().toString();
            boolean allowed = acl.isAllowed("RMI", clientHost, "127.0.0.1", 14000);

            // Log detalhado
            String logMessage = String.format(
                "[%s] RMI | Origem: %s | Destino: 127.0.0.1:14000 | Validação ACL: %s | Conteúdo: generateReport(sensorId=%s...)",
                timestamp,
                clientHost,
                allowed ? "PERMITIDO" : "NEGADO",
                encryptedSensorId != null && encryptedSensorId.length() > 20 ?
                    encryptedSensorId.substring(0, 20) : encryptedSensorId
            );
            logToFile(logMessage);

            // Validar contra ACL - RMI na porta 12000 (ou 14000 do ACLFirewall)
            if (!allowed) {
                System.err.println("ACLFirewall: ACESSO NEGADO - RMI de " + clientHost);
                System.out.println("===========================================\n");
                throw new RemoteException("Acesso negado pela ACL", new NoSuchAccess("Cliente " + clientHost + " não tem permissão para acessar generateReport"));
            }

            System.out.println("ACLFirewall: ACESSO PERMITIDO - RMI de " + clientHost);

            // Verificar se ProxyFireWall está conectado
            if (proxyStub == null) {
                System.err.println("ACLFirewall: ProxyFireWall não está conectado!");
                throw new RemoteException("ProxyFireWall não disponível");
            }

            // Encaminhar para ProxyFireWall
            System.out.println("ACLFirewall: Encaminhando para ProxyFireWall...");
            String report = proxyStub.generateReport(encryptedHeader, encryptedToken, encryptedSensorId, encryptedStartDate, encryptedEndDate);

            System.out.println("ACLFirewall: Relatório gerado com sucesso");
            System.out.println("===========================================\n");

            return report;

        } catch (java.rmi.server.ServerNotActiveException e) {
            System.err.println("ACLFirewall: Não foi possível obter IP do cliente");
            throw new RemoteException("Erro ao validar cliente", e);
        }
    }

    /**
     * Main para testar o ACLFirewall
     */
    public static void main() {
        int port = 8080; // Porta padrão

        try {
            ACLFirewall firewall = new ACLFirewall(port);

            // Adicionar regra RMI wildcard - permite qualquer IP de origem
            firewall.getACL().addRule("RMI", "0.0.0.0", "127.0.0.1", 14000);
            System.out.println("ACLFirewall: Regra RMI wildcard adicionada (permite qualquer cliente)");

            // Exportar como objeto RMI na porta 14000
            DataCenterInterface aclStub = (DataCenterInterface) UnicastRemoteObject.exportObject(firewall, 14000);
            LocateRegistry.createRegistry(14000);
            LocateRegistry.getRegistry(14000).rebind("ACLDataCenter", aclStub);

            System.out.println("ACLFirewall: Objeto RMI exportado na porta 14000");

            // Adicionar shutdown hook
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                System.out.println("\n=== Encerrando ACLFirewall ===");

                // Encerrar executor de reconexão
                if (firewall.reconnectionExecutor != null && !firewall.reconnectionExecutor.isShutdown()) {
                    firewall.reconnectionExecutor.shutdown();
                    try {
                        if (!firewall.reconnectionExecutor.awaitTermination(3, java.util.concurrent.TimeUnit.SECONDS)) {
                            firewall.reconnectionExecutor.shutdownNow();
                        }
                    } catch (InterruptedException e) {
                        firewall.reconnectionExecutor.shutdownNow();
                    }
                }

                AccessControlList aclRef = firewall.getACL();
                System.out.println("Regras carregadas:");
                System.out.println("  - UDP rules: " + aclRef.UDPrules.size());
                System.out.println("  - TCP rules: " + aclRef.TCPrules.size());
                System.out.println("  - RMI rules: " + aclRef.RMIrules.size());
                firewall.stop();
            }));

            System.out.println("\nACLFirewall rodando:");
            System.out.println("  - UDP: porta " + port);
            System.out.println("  - TCP: porta " + (port + 1));
            System.out.println("  - RMI: porta 14000 (ACLDataCenter)");
            System.out.println("Pressione Ctrl+C para encerrar\n");

        } catch (Exception e) {
            System.err.println("Erro ao iniciar ACLFirewall: " + e.getMessage());
            e.printStackTrace();
        }
    }

}
