package me.thanhtnt2.disconnectum.optimization.compat;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

final class MineColoniesBridge implements SlownessControl {

    // MineColonies is GPLv3, so keep this reflection-only (zero compile/runtime dep)
    private static final String STATE_MACHINE_CLASS =
            "com.minecolonies.api.entity.ai.statemachine.tickratestatemachine.TickRateStateMachine";
    private static final String SLOWNESS_FIELD = "slownessFactor";

    private final Field slownessField;

    private MineColoniesBridge(Field slownessField) {
        this.slownessField = slownessField;
    }

    static MineColoniesBridge create(ClassLoader loader) throws ReflectiveOperationException {
        return create(Class.forName(STATE_MACHINE_CLASS, false, loader));
    }

    static MineColoniesBridge create(Class<?> stateMachineClass) throws ReflectiveOperationException {
        Field field = stateMachineClass.getField(SLOWNESS_FIELD);
        int mods = field.getModifiers();
        if (field.getType() != double.class || !Modifier.isStatic(mods) || Modifier.isFinal(mods)) {
            throw new NoSuchFieldException(
                    "Unexpected signature for " + stateMachineClass.getName() + "#" + SLOWNESS_FIELD);
        }
        return new MineColoniesBridge(field);
    }

    @Override
    public double readSlownessFactor() {
        try {
            return slownessField.getDouble(null);
        } catch (IllegalAccessException | RuntimeException exception) {
            throw new MineColoniesBridgeException("Failed reading MineColonies slownessFactor", exception);
        }
    }

    @Override
    public void writeSlownessFactor(double value) {
        try {
            slownessField.setDouble(null, value);
        } catch (IllegalAccessException | RuntimeException exception) {
            throw new MineColoniesBridgeException("Failed writing MineColonies slownessFactor", exception);
        }
    }

    static final class MineColoniesBridgeException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        MineColoniesBridgeException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
