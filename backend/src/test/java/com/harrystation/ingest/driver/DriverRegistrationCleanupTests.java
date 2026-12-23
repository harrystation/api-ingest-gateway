package com.harrystation.ingest.driver;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.net.URL;
import java.util.jar.*;
import org.junit.jupiter.api.Test;
class DriverRegistrationCleanupTests {
    @Test void repeatedDriverValidationDoesNotLeaveGlobalRegistrationsBehind() throws Exception {
        Path probeJar=Files.createTempFile("gateway-driver-probe-",".jar");
        String resource=DriverRegistrationProbe.class.getName().replace('.','/')+".class";
        try {
            try(var jar=new JarOutputStream(Files.newOutputStream(probeJar));var input=getClass().getClassLoader().getResourceAsStream(resource)) {
                jar.putNextEntry(new JarEntry(resource));input.transferTo(jar);jar.closeEntry();
            }
            URL h2=org.h2.Driver.class.getProtectionDomain().getCodeSource().getLocation();
            Class.forName("org.h2.Driver", true, getClass().getClassLoader());
            for(int i=0;i<10;i++) {
                var loader=new DriverClassLoader(new URL[]{h2,probeJar.toUri().toURL()},getClass().getClassLoader());
                var count=Class.forName(DriverRegistrationProbe.class.getName(),true,loader).getMethod("ownedCount");
                try {
                    Class.forName("org.h2.Driver",true,loader).getDeclaredConstructor().newInstance();
                    assertTrue((Integer)count.invoke(null)>0,"vendor static initializer self-registers its driver");
                } finally {loader.close();}
                assertEquals(0,count.invoke(null),"closing loader must remove its DriverManager roots");
                assertSame(org.h2.Driver.class,
                    java.sql.DriverManager.getDriver("jdbc:h2:mem:parent-driver-still-registered").getClass(),
                    "cleanup must preserve the built-in parent driver registration");
                loader.close(); // Closing twice is safe.
            }
        } finally {Files.deleteIfExists(probeJar);}
    }
}
