package com.harrystation.ingest.config;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionTemplate;
class SystemConfigCacheRaceTests {
    @Test void staleReadCannotRepopulateCacheAfterUpdate() throws Exception {
        var repo=mock(SystemConfigRepository.class);
        var service=new SystemConfigService(repo,mock(TransactionTemplate.class));
        String key=ConfigKeys.AUTH_REGISTRATION_ENABLED;
        var stored=new AtomicReference<>("true");var first=new AtomicBoolean(true);
        var loaded=new CountDownLatch(1);var release=new CountDownLatch(1);
        when(repo.find(key)).thenAnswer(call -> {
            String value=stored.get();
            if(first.compareAndSet(true,false)) {
                loaded.countDown();assertTrue(release.await(5,TimeUnit.SECONDS));
            }
            return new SystemConfigRow(key,value,"BOOL","auth","test",false,0,null,null);
        });
        doAnswer(call -> {stored.set(call.getArgument(1));return null;})
            .when(repo).updateValue(eq(key),anyString(),anyString());
        var executor=Executors.newSingleThreadExecutor();
        try {
            var oldRead=executor.submit(()->service.getBoolean(key,false));
            assertTrue(loaded.await(5,TimeUnit.SECONDS));
            service.updateValues(Map.of(key,"false"),"review");
            release.countDown();
            assertFalse(oldRead.get(5,TimeUnit.SECONDS));
            assertFalse(service.getBoolean(key,true));
        } finally {release.countDown();executor.shutdownNow();}
    }
}
