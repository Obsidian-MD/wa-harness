package com.wa.mods.api;

/** Supplies the on/off dot shown next to a settings entry. Return {@code null} for no dot. */
public interface StateSupplier {
    Boolean get();
}
