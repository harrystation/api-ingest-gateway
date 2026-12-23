package com.harrystation.ingest.driver;
/** Loaded into the driver loader so DriverManager's caller visibility is correct. */
public final class DriverRegistrationProbe {
    public static int ownedCount() {
        int count=0;
        var drivers=java.sql.DriverManager.getDrivers();
        while(drivers.hasMoreElements())if(drivers.nextElement().getClass().getClassLoader()==DriverRegistrationProbe.class.getClassLoader())count++;
        return count;
    }
}
