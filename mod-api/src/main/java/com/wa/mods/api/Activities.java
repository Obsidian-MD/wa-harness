package com.wa.mods.api;

/** Registry for WhatsApp activity lifecycle callbacks. Registrations are dropped on disable. */
public interface Activities {
    void add(ActivityListener listener);
}
