package com.harrystation.ingest.driver;

import java.net.URL;
import java.net.URLClassLoader;
import java.io.IOException;

/**
 * Loads an uploaded JDBC driver from its own jar first, while keeping JDK and
 * Jakarta APIs parent-first. This allows a driver artifact to override a
 * same-named class from the application classpath and keeps uploaded driver
 * versions isolated from each other.
 */
final class DriverClassLoader extends URLClassLoader {
    private final Class<?> cleanupClass;

    DriverClassLoader(URL[] urls, ClassLoader parent) throws IOException {
        super(urls, parent);
        String name = DriverRegistrationCleanup.class.getName();
        // Define trusted application bytecode directly; an uploaded jar cannot replace it.
        try (var input = parent().getResourceAsStream(name.replace('.', '/') + ".class")) {
            if (input == null) throw new IOException("Missing JDBC cleanup helper");
            byte[] bytes = input.readAllBytes();
            cleanupClass = defineClass(name, bytes, 0, bytes.length);
        } catch (IOException | RuntimeException | Error ex) {
            try { super.close(); } catch (IOException closeFailure) { ex.addSuppressed(closeFailure); }
            throw ex;
        }
    }

    @Override
    public void close() throws IOException {
        IOException failure = null;
        try {
            cleanupClass.getMethod("deregisterOwned").invoke(null);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            failure = new IOException("Unable to release JDBC driver registrations", ex);
        } finally {
            try { super.close(); } catch (IOException ex) {
                if (failure == null) failure = ex; else failure.addSuppressed(ex);
            }
        }
        if (failure != null) throw failure;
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
