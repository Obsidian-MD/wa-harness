package com.wa.harness;

import android.security.keystore.KeyGenParameterSpec;
import android.util.Log;

import java.security.InvalidAlgorithmParameterException;
import java.security.KeyPair;
import java.security.KeyPairGeneratorSpi;
import java.security.KeyStore;
import java.security.Provider;
import java.security.ProviderException;
import java.security.SecureRandom;
import java.security.Security;
import java.security.spec.AlgorithmParameterSpec;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Locale;
import java.util.Set;

/**
 * Intercepts AndroidKeyStore KeyPairGenerator only when an attestationChallenge
 * is supplied,
 * preventing blacknoise / RegistrationKeyAttestation from sending a hardware
 * certificate
 * containing com.wa.harness to WhatsApp servers.
 */
public final class WaKeystoreAttestationBlocker {
    private static final String TAG = "WaHarness";
    private static final String PROVIDER_NAME = "AndroidKeyStore";
    private static volatile boolean sInstalled = false;

    private WaKeystoreAttestationBlocker() {
    }

    public static synchronized boolean install(WaRuntime.LogSink sink) {
        if (sInstalled) {
            return true;
        }
        try {
            clearPreviousAttestationAliases(sink);

            Provider[] providers = Security.getProviders();
            int pos = -1;
            Provider original = null;
            for (int i = 0; i < providers.length; i++) {
                if (PROVIDER_NAME.equals(providers[i].getName())) {
                    pos = i + 1; // Security.insertProviderAt is 1-based
                    original = providers[i];
                    break;
                }
            }
            if (original == null) {
                if (sink != null) {
                    sink.log("  AVISO AndroidKeyStore provider nao encontrado");
                }
                return false;
            }

            if (original instanceof BlockerProvider) {
                sInstalled = true;
                return true;
            }

            Provider wrapped = new BlockerProvider(original);
            Security.removeProvider(PROVIDER_NAME);
            int insertedAt = Security.insertProviderAt(wrapped, pos);
            sInstalled = insertedAt > 0;
            if (sink != null) {
                sink.log("  WaKeystoreAttestationBlocker instalado em pos=" + insertedAt);
            }
            return sInstalled;
        } catch (Throwable t) {
            if (sink != null) {
                sink.log("  AVISO WaKeystoreAttestationBlocker falhou: " + t);
            }
            return false;
        }
    }

    private static void clearPreviousAttestationAliases(WaRuntime.LogSink sink) {
        try {
            KeyStore ks = KeyStore.getInstance(PROVIDER_NAME);
            ks.load(null);
            Enumeration<String> aliases = ks.aliases();
            for (String alias : Collections.list(aliases)) {
                String lower = alias.toLowerCase(Locale.US);
                if (lower.contains("pony") || lower.contains("blacknoise") || lower.contains("well_of_wishes")) {
                    ks.deleteEntry(alias);
                    if (sink != null) {
                        sink.log("  [KeyStore] removido alias antigo: " + alias);
                    }
                } else if (sink != null) {
                    sink.log("  [KeyStore] alias mantido: " + alias);
                }
            }
        } catch (Throwable t) {
            if (sink != null) {
                sink.log("  AVISO clearPreviousAttestationAliases: " + t);
            }
        }
    }

    @SuppressWarnings("deprecation")
    private static final class BlockerProvider extends Provider {
        private final Provider delegate;

        BlockerProvider(Provider delegate) {
            super(delegate.getName(), delegate.getVersion(), delegate.getInfo());
            this.delegate = delegate;
        }

        @Override
        public Service getService(String type, String algorithm) {
            Service real = delegate.getService(type, algorithm);
            if (real != null && "KeyPairGenerator".equalsIgnoreCase(type)
                    && ("EC".equalsIgnoreCase(algorithm) || "RSA".equalsIgnoreCase(algorithm))) {
                return new InterceptingService(this, type, algorithm, real);
            }
            return real;
        }

        @Override
        public synchronized Set<Service> getServices() {
            return delegate.getServices();
        }
    }

    private static final class InterceptingService extends Provider.Service {
        private final Provider.Service realService;

        InterceptingService(Provider provider, String type, String algorithm, Provider.Service realService) {
            super(provider, type, algorithm, DelegatingKeyPairGeneratorSpi.class.getName(), null, null);
            this.realService = realService;
        }

        @Override
        public Object newInstance(Object constructorParameter) {
            try {
                Object realSpi = realService.newInstance(constructorParameter);
                if (realSpi instanceof KeyPairGeneratorSpi) {
                    return new DelegatingKeyPairGeneratorSpi((KeyPairGeneratorSpi) realSpi);
                }
                return realSpi;
            } catch (Throwable t) {
                throw new ProviderException("Failed to instantiate KeyPairGeneratorSpi", t);
            }
        }
    }

    private static final class DelegatingKeyPairGeneratorSpi extends KeyPairGeneratorSpi {
        private final KeyPairGeneratorSpi realSpi;

        DelegatingKeyPairGeneratorSpi(KeyPairGeneratorSpi realSpi) {
            this.realSpi = realSpi;
        }

        @Override
        public void initialize(int keysize, SecureRandom random) {
            realSpi.initialize(keysize, random);
        }

        @Override
        public void initialize(AlgorithmParameterSpec params, SecureRandom random)
                throws InvalidAlgorithmParameterException {
            if (params instanceof KeyGenParameterSpec) {
                KeyGenParameterSpec spec = (KeyGenParameterSpec) params;
                if (spec.getAttestationChallenge() != null) {
                    Log.w(TAG, "[KeyStore Blocker] Bloqueando attestationChallenge para alias="
                            + spec.getKeystoreAlias());
                    throw new ProviderException("KeyAttestation suppressed by WA Harness");
                }
            }
            realSpi.initialize(params, random);
        }

        @Override
        public KeyPair generateKeyPair() {
            return realSpi.generateKeyPair();
        }
    }
}
