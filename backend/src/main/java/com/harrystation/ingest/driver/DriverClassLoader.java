package com.harrystation.ingest.driver;

import java.net.URL;
import java.net.URLClassLoader;

/**
 * Loads an uploaded JDBC driver from its own jar first, while keeping JDK and
 * Jakarta APIs parent-first. This allows a driver artifact to override a
 * same-named class from the application classpath and keeps uploaded driver
 * versions isolated from each other.
 */
final class DriverClassLoader extends URLClassLoader {

    DriverClassLoader(URL[] urls, ClassLoader parent) {
        super(urls, parent);
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        synchronized (getClassLoadingLock(name)) {
            Class<?> loaded = findLoadedClass(name);
            if (loaded == null) {
                if (parentFirst(name)) {
                    loaded = parent().loadClass(name);
                } else {
                    try {
                        loaded = findClass(name);
                    } catch (ClassNotFoundException ex) {
                        loaded = parent().loadClass(name);
                    }
                }
            }
            if (resolve) {
                resolveClass(loaded);
            }
            return loaded;
        }
    }

    private ClassLoader parent() {
        ClassLoader parent = getParent();
        return parent == null ? ClassLoader.getSystemClassLoader() : parent;
    }

    private static boolean parentFirst(String name) {
        return name.startsWith("java.")
            || name.startsWith("javax.")
            || name.startsWith("jakarta.");
    }
}
