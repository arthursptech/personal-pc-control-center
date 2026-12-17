package com.personalpc.controlcenter;

import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
class CollectorRelease {
    @GetMapping("/api/v1/collector/releases/{file}")
    ResponseEntity<FileSystemResource> release(@PathVariable String file) {
        Path path = Path.of("releases", file);
        if (!file.matches("latest[.]json|[0-9]+[.][0-9]+[.][0-9]+[.](jar|dll)") || !Files.isRegularFile(path)) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new FileSystemResource(path));
    }
}
