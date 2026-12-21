package com.wa.harness;

import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;

import java.io.FileDescriptor;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Wraps ServiceConnection / IBinder for Google Play Services (com.google.android.gms) so
 * IGmsServiceBroker.getService() (transact code 46) SecurityException("Unknown calling package
 * name 'com.whatsapp'") is downgraded in-place to EX_ILLEGAL_STATE (-5), which BaseGmsClient
 * catches cleanly as a non-fatal RuntimeException instead of crashing the process.
 */
public final class WaGmsBinderProxy {
    private static final String TAG = "WaHarness";
    private static final String GMS_PACKAGE = "com.google.android.gms";
    private static final int TRANSACTION_GMS_GET_SERVICE = 46;
    private static final int EX_SECURITY = -1;
    private static final int EX_ILLEGAL_STATE = -5;

    private static final Map<ServiceConnection, ServiceConnection> sWrappedConns = new IdentityHashMap<>();

    private WaGmsBinderProxy() {}

    public static boolean isGmsServiceIntent(Intent intent) {
        if (intent == null) {
            return false;
        }
        if (GMS_PACKAGE.equals(intent.getPackage())) {
            return true;
        }
        ComponentName cn = intent.getComponent();
        return cn != null && GMS_PACKAGE.equals(cn.getPackageName());
    }

    public static ServiceConnection wrapIfGms(Intent service, ServiceConnection conn) {
        if (conn == null || !isGmsServiceIntent(service)) {
            return conn;
        }
        synchronized (sWrappedConns) {
            ServiceConnection existing = sWrappedConns.get(conn);
            if (existing != null) {
                return existing;
            }
            ServiceConnection wrapped = new GmsServiceConnectionWrapper(conn);
            sWrappedConns.put(conn, wrapped);
            return wrapped;
        }
    }

    public static ServiceConnection unwrapForUnbind(ServiceConnection conn) {
        if (conn == null) {
            return null;
        }
        synchronized (sWrappedConns) {
            ServiceConnection wrapped = sWrappedConns.remove(conn);
            return wrapped != null ? wrapped : conn;
        }
    }

    private static final class GmsServiceConnectionWrapper implements ServiceConnection {
        private final ServiceConnection delegate;

        GmsServiceConnectionWrapper(ServiceConnection delegate) {
            this.delegate = delegate;
        }

        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            IBinder wrapped = (service != null && !(service instanceof GmsBinderDelegate))
                    ? new GmsBinderDelegate(service)
                    : service;
            delegate.onServiceConnected(name, wrapped);
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            delegate.onServiceDisconnected(name);
        }

        @Override
        public void onBindingDied(ComponentName name) {
            delegate.onBindingDied(name);
        }

        @Override
        public void onNullBinding(ComponentName name) {
            delegate.onNullBinding(name);
        }
    }

    private static final class GmsBinderDelegate implements IBinder {
        private final IBinder target;

        GmsBinderDelegate(IBinder target) {
            this.target = target;
        }

        @Override
        public String getInterfaceDescriptor() throws RemoteException {
            return target.getInterfaceDescriptor();
        }

        @Override
        public boolean pingBinder() {
            return target.pingBinder();
        }

        @Override
        public boolean isBinderAlive() {
            return target.isBinderAlive();
        }

        @Override
        public IInterface queryLocalInterface(String descriptor) {
            return target.queryLocalInterface(descriptor);
        }

        @Override
        public void dump(FileDescriptor fd, String[] args) throws RemoteException {
            target.dump(fd, args);
        }

        @Override
        public void dumpAsync(FileDescriptor fd, String[] args) throws RemoteException {
            target.dumpAsync(fd, args);
        }

        @Override
        public boolean transact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            boolean ok = target.transact(code, data, reply, flags);
            if (code == TRANSACTION_GMS_GET_SERVICE && reply != null && reply.dataSize() >= 4) {
                throwIfUnknownCallingPackage(reply);
            }
            return ok;
        }

        @Override
        public void linkToDeath(DeathRecipient recipient, int flags) throws RemoteException {
            target.linkToDeath(recipient, flags);
        }

        @Override
        public boolean unlinkToDeath(DeathRecipient recipient, int flags) {
            return target.unlinkToDeath(recipient, flags);
        }

        private static void throwIfUnknownCallingPackage(Parcel reply) {
            String unknownPkgMsg = null;
            try {
                reply.setDataPosition(0);
                int exCode = reply.readInt();
                if (exCode == EX_SECURITY) {
                    String msg = reply.readString();
                    if (msg != null && msg.contains("Unknown calling package")) {
                        unknownPkgMsg = msg;
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                reply.setDataPosition(0);
            }
            if (unknownPkgMsg != null) {
                // Binder reply parcels are read-only ashmem, so do not mutate reply in-place.
                // Throwing IllegalStateException (a RuntimeException, not SecurityException)
                // hits BaseGmsClient.getRemoteService() catch (RuntimeException) cleanly.
                Log.w(TAG, "[GMS Binder] Downgraded SecurityException -> IllegalStateException: " + unknownPkgMsg);
                throw new IllegalStateException(unknownPkgMsg);
            }
        }
    }
}
