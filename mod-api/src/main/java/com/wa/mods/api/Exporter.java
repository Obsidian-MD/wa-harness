package com.wa.mods.api;

import java.io.IOException;
import java.io.OutputStream;

public interface Exporter {
    void write(OutputStream out) throws IOException;
}
