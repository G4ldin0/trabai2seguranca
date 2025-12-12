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
        ACLEntry entryToCheck = new ACLEntry(IPsource, IPdestination, PortDestination);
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
        System.out.println("Checking " + protocol + " rule: " + entryToCheck);
        return rules.contains(entryToCheck);
    }
}
