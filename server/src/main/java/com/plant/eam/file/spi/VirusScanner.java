package com.plant.eam.file.spi;

import java.nio.file.Path;

public interface VirusScanner {
    void scan(Path file);
}
