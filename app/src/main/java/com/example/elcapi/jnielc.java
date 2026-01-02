package com.example.elcapi;
public class jnielc {
    static { System.loadLibrary("jnielc"); }
    public static native int seekstart();
    public static native int seekstop();
    public static native int ledseek(int flag, int progress);
}
