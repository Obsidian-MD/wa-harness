package com.wa.mods.api;

import java.util.List;

public interface PackHandler {
    /** The enabled packs of the handled type, after any install, removal or toggle. */
    void onChanged(List<PackInfo> enabled);
}
