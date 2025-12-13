package com.ufersa.EnvironmentalMonitoring.Security;

import java.util.Vector;

record ACLEntry(String IPsource, String IPdestination, int PortDestination){}

public class AccessControlList {
    Vector<ACLEntry> RMIrules;
    Vector<ACLEntry> TCPrules;
    Vector<ACLEntry> UDPrules;

    public AccessControlList() {
        RMIrules = new Vector<>();
        TCPrules = new Vector<>();
        UDPrules = new Vector<>();
    }

    public void addRule(String protocol, String IPsource, String IPdestination, int PortDestination) {
        ACLEntry entry = new ACLEntry(IPsource, IPdestination, PortDestination);
        switch (protocol.toUpperCase()) {
            case "RMI":
                RMIrules.add(entry);
                break;
            case "TCP":
                TCPrules.add(entry);
                break;
            case "UDP":
                UDPrules.add(entry);
                break;
            default:
                throw new IllegalArgumentException("Unsupported protocol: " + protocol);
        }
    }

    public boolean isAllowed(String protocol, String IPsource, String IPdestination, int PortDestination) {
        Vector<ACLEntry> rules;

        switch (protocol.toUpperCase()) {
            case "RMI":
                rules = RMIrules;
                break;
            case "TCP":
                rules = TCPrules;
                break;
            case "UDP":
                rules = UDPrules;
                break;
            default:
                throw new IllegalArgumentException("Unsupported protocol: " + protocol);
        }

        System.out.println("Checking " + protocol + " rule from " + IPsource + " to " + IPdestination + ":" + PortDestination);

        // Verificar regras - suportar wildcard 0.0.0.0 para IPsource
        for (ACLEntry rule : rules) {
            // Se a regra tem 0.0.0.0 como IPsource, aceita qualquer IP de origem
            if (rule.IPsource().equals("0.0.0.0")) {
                // Verificar se destino e porta batem
                if (rule.IPdestination().equals(IPdestination) && rule.PortDestination() == PortDestination) {
                    System.out.println("  -> Permitido por wildcard rule: " + rule);
                    return true;
                }
            }
            // Verificar match exato
            else if (rule.IPsource().equals(IPsource) &&
                     rule.IPdestination().equals(IPdestination) &&
                     rule.PortDestination() == PortDestination) {
                System.out.println("  -> Permitido por exact match rule: " + rule);
                return true;
            }
        }

        System.out.println("  -> NEGADO - Nenhuma regra encontrada");
        return false;
    }
}
