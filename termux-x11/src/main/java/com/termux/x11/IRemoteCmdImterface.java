/*
 * This file is auto-generated.  DO NOT MODIFY.
 * Using: /tmp/eka-android-sdk/build-tools/35.0.0/aidl --lang=java -p /root/.cache/windroid-build/android-sdk/platforms/android-36/framework.aidl -I /root/windroid/termux-x11/src/main/aidl -o /root/windroid/termux-x11/build/manual-aidl /root/windroid/termux-x11/src/main/aidl/com/termux/x11/IRemoteCmdImterface.aidl
 */
package com.termux.x11;
public interface IRemoteCmdImterface extends android.os.IInterface
{
  /** Default implementation for IRemoteCmdImterface. */
  public static class Default implements com.termux.x11.IRemoteCmdImterface
  {
    @Override public void exit(int code, java.lang.String output) throws android.os.RemoteException
    {
    }
    @Override
    public android.os.IBinder asBinder() {
      return null;
    }
  }
  /** Local-side IPC implementation stub class. */
  public static abstract class Stub extends android.os.Binder implements com.termux.x11.IRemoteCmdImterface
  {
    /** Construct the stub at attach it to the interface. */
    @SuppressWarnings("this-escape")
    public Stub()
    {
      this.attachInterface(this, DESCRIPTOR);
    }
    /**
     * Cast an IBinder object into an com.termux.x11.IRemoteCmdImterface interface,
     * generating a proxy if needed.
     */
    public static com.termux.x11.IRemoteCmdImterface asInterface(android.os.IBinder obj)
    {
      if ((obj==null)) {
        return null;
      }
      android.os.IInterface iin = obj.queryLocalInterface(DESCRIPTOR);
      if (((iin!=null)&&(iin instanceof com.termux.x11.IRemoteCmdImterface))) {
        return ((com.termux.x11.IRemoteCmdImterface)iin);
      }
      return new com.termux.x11.IRemoteCmdImterface.Stub.Proxy(obj);
    }
    @Override public android.os.IBinder asBinder()
    {
      return this;
    }
    @Override public boolean onTransact(int code, android.os.Parcel data, android.os.Parcel reply, int flags) throws android.os.RemoteException
    {
      java.lang.String descriptor = DESCRIPTOR;
      if (code >= android.os.IBinder.FIRST_CALL_TRANSACTION && code <= android.os.IBinder.LAST_CALL_TRANSACTION) {
        data.enforceInterface(descriptor);
      }
      if (code == INTERFACE_TRANSACTION) {
        reply.writeString(descriptor);
        return true;
      }
      switch (code)
      {
        case TRANSACTION_exit:
        {
          int _arg0;
          _arg0 = data.readInt();
          java.lang.String _arg1;
          _arg1 = data.readString();
          this.exit(_arg0, _arg1);
          reply.writeNoException();
          break;
        }
        default:
        {
          return super.onTransact(code, data, reply, flags);
        }
      }
      return true;
    }
    private static class Proxy implements com.termux.x11.IRemoteCmdImterface
    {
      private android.os.IBinder mRemote;
      Proxy(android.os.IBinder remote)
      {
        mRemote = remote;
      }
      @Override public android.os.IBinder asBinder()
      {
        return mRemote;
      }
      public java.lang.String getInterfaceDescriptor()
      {
        return DESCRIPTOR;
      }
      @Override public void exit(int code, java.lang.String output) throws android.os.RemoteException
      {
        android.os.Parcel _data = android.os.Parcel.obtain();
        android.os.Parcel _reply = android.os.Parcel.obtain();
        try {
          _data.writeInterfaceToken(DESCRIPTOR);
          _data.writeInt(code);
          _data.writeString(output);
          boolean _status = mRemote.transact(Stub.TRANSACTION_exit, _data, _reply, 0);
          _reply.readException();
        }
        finally {
          _reply.recycle();
          _data.recycle();
        }
      }
    }
    static final int TRANSACTION_exit = (android.os.IBinder.FIRST_CALL_TRANSACTION + 0);
  }
  /** @hide */
  public static final java.lang.String DESCRIPTOR = "com.termux.x11.IRemoteCmdImterface";
  public void exit(int code, java.lang.String output) throws android.os.RemoteException;
}
