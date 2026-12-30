package com.mbn.USPBWP;

public class LandingMomentum {
    public final float yaw;
    public final float pitch;
    public final double vx;
    public final double vz;
    public final int slideTicks;

    public LandingMomentum(float yaw, float pitch, double vx, double vz, int slideTicks) {
        this.yaw = yaw;
        this.pitch = pitch;
        this.vx = vx;
        this.vz = vz;
        this.slideTicks = slideTicks;
    }
}