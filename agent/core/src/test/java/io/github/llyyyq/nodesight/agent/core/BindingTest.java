package io.github.llyyyq.nodesight.agent.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.UUID;
import java.io.IOException;
import static org.junit.jupiter.api.Assertions.*;

class BindingTest {
    @Test
    void privateAtomicBindingNeverOverwrites(@TempDir Path dir) throws Exception {
        var first = new Binding("https://127.0.0.1:443", "test", UUID.randomUUID().toString(), "dummy");
        first.save(dir);
        assertThrows(IOException.class, () -> new Binding(first.center(), "new", first.deviceId(), "other").save(dir));
        assertEquals(first, Binding.load(dir));
        assertFalse(first.toString().contains("dummy"));
        var file = Binding.destination(dir);
        var acl = java.nio.file.Files.getFileAttributeView(file, java.nio.file.attribute.AclFileAttributeView.class);
        if (acl == null) {
            java.nio.file.Files.setPosixFilePermissions(file,
                    java.nio.file.attribute.PosixFilePermissions.fromString("rw-r-----"));
        } else {
            var other = file.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName("Everyone");
            var entry = java.nio.file.attribute.AclEntry.newBuilder(acl.getAcl().getFirst())
                    .setPrincipal(other).setPermissions(java.nio.file.attribute.AclEntryPermission.READ_DATA).build();
            acl.setAcl(java.util.List.of(acl.getAcl().getFirst(), entry));
        }
        assertThrows(IOException.class, () -> Binding.load(dir));
    }

    @Test
    void onlyExplicitLoopbackHttps() throws Exception {
        Binding.target("https://127.0.0.1:8443");
        for (String url : new String[]{"http://127.0.0.1:443", "https://localhost:443", "https://127.0.0.1:1/",
                "https://127.0.0.1:443?q", "https://127.0.0.1:65536"}) {
            assertThrows(IOException.class, () -> Binding.target(url));
        }
    }
}
