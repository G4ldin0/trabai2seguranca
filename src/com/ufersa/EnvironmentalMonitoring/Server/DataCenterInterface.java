package com.ufersa.EnvironmentalMonitoring.Server;

import java.rmi.Remote;

public interface DataCenterInterface extends Remote {
    String generateReport(String encryptedHeader, String encryptedToken, String encryptedSensorId, String encryptedStartDate, String encryptedEndDate) throws java.rmi.RemoteException;
}
