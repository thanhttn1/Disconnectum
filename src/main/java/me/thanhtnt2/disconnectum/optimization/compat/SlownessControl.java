package me.thanhtnt2.disconnectum.optimization.compat;

interface SlownessControl {

    double readSlownessFactor();

    void writeSlownessFactor(double value);
}
