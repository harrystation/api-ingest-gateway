package com.harrystation.ingest.driver;

import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;

/** Must execute inside the owning loader: DriverManager filters by caller loader. */
public final class DriverRegistrationCleanup {
    private DriverRegistrationCleanup() {}

    public static void deregisterOwned() throws SQLException {
        var drivers = DriverManager.getDrivers();
        ClassLoader owner = DriverRegistrationCleanup.class.getClassLoader();
        while (drivers.hasMoreElements()) {
            Driver driver = drivers.nextElement();
            if (driver.getClass().getClassLoader() == owner) {
                DriverManager.deregisterDriver(driver);
            }
        }
    }
}
