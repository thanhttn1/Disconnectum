package me.thanhtnt2.disconnectum.optimization.throttle;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Optional;

final class ChunkyBridge implements ChunkyControl {

    // Chunky is GPLv3; reflection keeps MIT/GPLv3 separate and degrades safely on API changes
    private static final String PROVIDER_CLASS = "org.popcraft.chunky.ChunkyProvider";
    private static final String API_CLASS = "org.popcraft.chunky.api.ChunkyAPI";

    private final Method getInstance;
    private final Method getApi;
    private final Method getGenerationTasks;
    private final Method isRunningMethod;
    private final Method pauseTask;
    private final Method continueTask;

    // optional hooks for detecting /chunky cancel so we don't spam resume retries
    private final Method getServer;
    private final Method getWorld;
    private final Method getTaskLoader;
    private final Method loadTask;
    private final Method isCancelled;

    private ChunkyBridge(Method getInstance, Method getApi, Method getGenerationTasks,
                         Method isRunningMethod, Method pauseTask, Method continueTask,
                         Method getServer, Method getWorld, Method getTaskLoader,
                         Method loadTask, Method isCancelled) {
        this.getInstance = getInstance;
        this.getApi = getApi;
        this.getGenerationTasks = getGenerationTasks;
        this.isRunningMethod = isRunningMethod;
        this.pauseTask = pauseTask;
        this.continueTask = continueTask;
        this.getServer = getServer;
        this.getWorld = getWorld;
        this.getTaskLoader = getTaskLoader;
        this.loadTask = loadTask;
        this.isCancelled = isCancelled;
    }

    static ChunkyBridge create(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> providerClass = Class.forName(PROVIDER_CLASS, false, loader);
        Class<?> apiClass = Class.forName(API_CLASS, false, loader);
        Method getInstance = providerClass.getMethod("get");
        Class<?> chunkyClass = getInstance.getReturnType();

        Method getApi = chunkyClass.getMethod("getApi");
        Method getGenerationTasks = chunkyClass.getMethod("getGenerationTasks");
        Method isRunningMethod = apiClass.getMethod("isRunning", String.class);
        Method pauseTask = apiClass.getMethod("pauseTask", String.class);
        Method continueTask = apiClass.getMethod("continueTask", String.class);

        Method getServer = null;
        Method getWorld = null;
        Method getTaskLoader = null;
        Method loadTask = null;
        Method isCancelled = null;
        try {
            getServer = chunkyClass.getMethod("getServer");
            getTaskLoader = chunkyClass.getMethod("getTaskLoader");
            Class<?> serverClass = getServer.getReturnType();
            Class<?> taskLoaderClass = getTaskLoader.getReturnType();
            getWorld = serverClass.getMethod("getWorld", String.class);
            Class<?> worldClass = Class.forName("org.popcraft.chunky.platform.World", false, loader);
            loadTask = taskLoaderClass.getMethod("loadTask", worldClass);
            Class<?> taskClass = Class.forName("org.popcraft.chunky.GenerationTask", false, loader);
            isCancelled = taskClass.getMethod("isCancelled");
        } catch (ReflectiveOperationException ignored) {
            getServer = null;
            getWorld = null;
            getTaskLoader = null;
            loadTask = null;
            isCancelled = null;
        }

        return new ChunkyBridge(getInstance, getApi, getGenerationTasks, isRunningMethod, pauseTask, continueTask,
                getServer, getWorld, getTaskLoader, loadTask, isCancelled);
    }

    @Override
    public List<String> runningWorlds() {
        Object chunky = currentChunky();
        if (chunky == null) {
            return List.of();
        }
        Object tasks = invoke(getGenerationTasks, chunky);
        if (tasks instanceof Map<?, ?> map) {
            return map.keySet().stream().map(String::valueOf).toList();
        }
        return List.of();
    }

    @Override
    public boolean isRunning(String world) {
        return callApi(isRunningMethod, world);
    }

    @Override
    public boolean pause(String world) {
        return callApi(pauseTask, world);
    }

    @Override
    public boolean resume(String world) {
        return callApi(continueTask, world);
    }

    @Override
    public boolean isSavedTaskCancelledOrMissing(String world) {
        if (getServer == null || getWorld == null || getTaskLoader == null || loadTask == null || isCancelled == null) {
            return false;
        }
        Object chunky = currentChunky();
        if (chunky == null) {
            return false;
        }
        try {
            Object server = invoke(getServer, chunky);
            Object loader = invoke(getTaskLoader, chunky);
            if (server == null || loader == null) {
                return false;
            }
            Object worldOpt = invoke(getWorld, server, world);
            if (!(worldOpt instanceof Optional<?> optWorld) || optWorld.isEmpty()) {
                return true;
            }
            Object taskOpt = invoke(loadTask, loader, optWorld.get());
            if (!(taskOpt instanceof Optional<?> optTask) || optTask.isEmpty()) {
                return true;
            }
            return Boolean.TRUE.equals(invoke(isCancelled, optTask.get()));
        } catch (ChunkyBridgeException ignored) {
            return false;
        }
    }

    private boolean callApi(Method method, String world) {
        Object chunky = currentChunky();
        if (chunky == null) {
            return false;
        }
        Object api = invoke(getApi, chunky);
        return api != null && Boolean.TRUE.equals(invoke(method, api, world));
    }

    private Object currentChunky() {
        try {
            return getInstance.invoke(null);
        } catch (InvocationTargetException exception) {
            // ChunkyProvider.get() throws IllegalStateException before ServerStarting / after ServerStopping
            if (exception.getCause() instanceof IllegalStateException) {
                return null;
            }
            throw new ChunkyBridgeException("Chunky call failed: " + getInstance.getName(), exception);
        } catch (IllegalAccessException exception) {
            throw new ChunkyBridgeException("Chunky call failed: " + getInstance.getName(), exception);
        }
    }

    private static Object invoke(Method method, Object target, Object... arguments) {
        try {
            return method.invoke(target, arguments);
        } catch (IllegalAccessException | InvocationTargetException exception) {
            throw new ChunkyBridgeException("Chunky call failed: " + method.getName(), exception);
        }
    }

    static final class ChunkyBridgeException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        ChunkyBridgeException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
