package android.app.admin;

import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;

import androidx.annotation.Keep;

/**
 * Compile-time shim for the framework's hidden device policy binder interface.
 *
 * This file is never loaded at runtime: every class in the android.* namespace is
 * resolved from the boot classpath, so the real framework IDevicePolicyManager and
 * its Stub.asInterface take over and dispatch the transaction with the correct code.
 * The shim only exists so {@link #forceUpdateUserSetupComplete} compiles. It is used
 * inside Shizuku's shell process, which holds the permission the method requires.
 */
@Keep
public interface IDevicePolicyManager extends IInterface {
    void forceUpdateUserSetupComplete(int userId);

    @SuppressWarnings("unused")
    @Keep
    abstract class Stub extends Binder implements IDevicePolicyManager {
        public static IDevicePolicyManager asInterface(IBinder obj) {
            throw new UnsupportedOperationException();
        }
    }
}
