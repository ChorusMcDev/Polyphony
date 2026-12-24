package io.canvasmc.canvas.compat;

import io.papermc.paper.connection.PlayerGameConnection;
import com.destroystokyo.paper.entity.Pathfinder;
import io.papermc.paper.math.Position;
import java.lang.invoke.CallSite;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.RegionAccessor;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Type;

/**
 * Links the call sites made by {@link CallRewriter}. What a call has to {@link MainThread#enter} is decided once, from the method's
 * declaration; calls that cannot touch a region are linked straight to their target.
 */
public final class CallSites {
    private CallSites() {}

    /** One way to find the region of a call in its arguments (receiver first). */
    private interface Step {
        @Nullable Object enter(Object[] args);
    }

    private static final Object MISS = new Object();
    private static final Step[] NO_STEPS = new Step[0];
    private static final Class<?>[] BOUND = {
        Entity.class, Block.class, BlockState.class, Chunk.class, Location.class, Inventory.class, InventoryView.class,
        DoubleChest.class, EntityEquipment.class, Pathfinder.class, PlayerGameConnection.class
    };
    private static final Set<String> PURE_LOCATION = Set.of(
        "getX", "getY", "getZ", "getBlockX", "getBlockY", "getBlockZ", "getYaw", "getPitch", "getWorld", "setWorld", "setX", "setY", "setZ",
        "setYaw", "setPitch", "set", "setRotation", "add", "subtract", "multiply", "offset", "zero", "distance", "distanceSquared", "length",
        "lengthSquared", "clone", "getDirection", "setDirection", "toVector", "toString", "serialize", "normalizeYaw", "normalizePitch",
        "toCenterLocation", "toBlockLocation", "toHighestLocationY", "toBlockKey", "toCenter", "toBlock", "x", "y", "z", "blockX", "blockY", "blockZ",
        "isFinite", "checkFinite");
    private static final Set<String> PURE_WORLD = Set.of("getName", "getUID", "getKey", "key", "getEnvironment", "getSeed", "getMinHeight", "getMaxHeight", "toString");
    /** Region threading lets a background thread do these at any time. Paper refuses, which shows with paused regions only. */
    private static final Set<String> REFUSED_LATE = Set.of("kick", "kickPlayer", "hidePlayer", "hideEntity", "showPlayer", "showEntity");
    private static final Map<Method, Step[]> REFLECTED = new ConcurrentHashMap<>();

    private static final MethodHandle ENTER;
    private static final MethodHandle LEAVE;
    private static final MethodHandle LEAVE_VOID;
    private static final MethodHandle FAIL;
    private static final MethodHandle RETRY;
    private static final MethodHandle REFLECT;
    private static final MethodHandle FOUND;
    private static final MethodHandle UNREFLECTED;
    private static final MethodHandle METAFACTORY;
    private static final MethodHandle PROXY;
    private static final MethodHandle BRAND;
    private static final MethodHandle DEFINE;
    private static final MethodHandle REWRITE_DEFINED;

    static {
        try {
            final MethodHandles.Lookup own = MethodHandles.lookup();
            ENTER = own.findStatic(CallSites.class, "enter", MethodType.methodType(Object.class, Step[].class, Object[].class));
            LEAVE = own.findStatic(CallSites.class, "leave", MethodType.methodType(Object.class, Throwable.class, Object.class, Object.class));
            LEAVE_VOID = own.findStatic(CallSites.class, "leave", MethodType.methodType(void.class, Throwable.class, Object.class));
            FAIL = own.findStatic(CallSites.class, "fail", MethodType.methodType(Object.class, Supplier.class));
            RETRY = own.findStatic(CallSites.class, "retry", MethodType.methodType(Object.class, MethodHandle.class, RuntimeException.class, Object[].class));
            REFLECT = own.findStatic(CallSites.class, "reflect", MethodType.methodType(Object.class, MethodHandle.class, Method.class, Object.class, Object[].class));
            FOUND = own.findStatic(CallSites.class, "found", MethodType.methodType(MethodHandle.class, MethodHandle.class, MethodHandles.Lookup.class, Class.class, String.class, MethodType.class));
            UNREFLECTED = own.findStatic(CallSites.class, "unreflected", MethodType.methodType(MethodHandle.class, MethodHandle.class, MethodHandles.Lookup.class, Method.class));
            METAFACTORY = own.findStatic(CallSites.class, "metafactory", MethodType.methodType(CallSite.class, MethodHandles.Lookup.class, String.class, MethodType.class, MethodType.class, MethodHandle.class, MethodType.class));
            PROXY = own.findStatic(CallSites.class, "proxy", MethodType.methodType(Object.class, Class.class, MethodHandle.class, MethodType.class, Object[].class));
            DEFINE = own.findStatic(CallSites.class, "define", MethodType.methodType(Object.class, MethodHandle.class, Object[].class));
            REWRITE_DEFINED = own.findStatic(CallSites.class, "rewriteDefined", MethodType.methodType(byte[].class, MethodHandles.Lookup.class, byte[].class));
            BRAND = own.findStatic(CallSites.class, "isBrandCompatible", MethodType.methodType(boolean.class, io.papermc.paper.ServerBuildInfo.class, net.kyori.adventure.key.Key.class));
        } catch (final ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    public static CallSite bootstrap(final MethodHandles.Lookup caller, final String name, final MethodType type,
                                     final int isStatic, final String owner, final String descriptor) throws Throwable {
        return new ConstantCallSite(link(caller, name, type, isStatic != 0, owner.replace('/', '.'), descriptor).asType(type));
    }

    private static MethodHandle link(final MethodHandles.Lookup caller, final String name, final MethodType erased,
                                     final boolean isStatic, final String owner, final String descriptor) throws Throwable {
        final ClassLoader loader = caller.lookupClass().getClassLoader();
        final Class<?> type;
        final MethodType signature;
        final MethodHandle target;
        // A missing method must fail here and now exactly like the instruction this replaced, not as a BootstrapMethodError
        try {
            type = Class.forName(owner, false, loader);
        } catch (final ClassNotFoundException e) {
            return failing(erased, () -> new NoClassDefFoundError(owner.replace('.', '/')));
        }
        try {
            signature = MethodType.fromMethodDescriptorString(descriptor, loader);
            // fixed arity, or asType would wrap the array of a varargs method into another array
            target = (isStatic ? caller.findStatic(type, name, signature) : caller.findVirtual(type, name, signature)).asFixedArity();
        } catch (final NoSuchMethodException | TypeNotPresentException e) {
            return failing(erased, () -> new NoSuchMethodError(describe(owner, name, descriptor)));
        } catch (final IllegalAccessException e) {
            return failing(erased, () -> new IllegalAccessError(e.getMessage()));
        }

        if (type == Method.class && name.equals("invoke")) {
            // target is bound to the plugin's class, which keeps reflection's access checks as they were
            return MethodHandles.insertArguments(REFLECT, 0, target);
        }
        if (type == java.lang.invoke.LambdaMetafactory.class) {
            return METAFACTORY;
        }
        if (type == MethodHandles.Lookup.class && !name.startsWith("define")) {
            final MethodHandle wrap = name.equals("unreflect") ? UNREFLECTED : FOUND;
            return MethodHandles.foldArguments(wrap, target);
        }
        if (name.equals("defineClass") && ClassLoader.class.isAssignableFrom(type)) {
            return rewriteRange(target);
        }
        if (type == MethodHandles.Lookup.class && name.startsWith("define")) {
            // (lookup, bytes, ...) -> target(lookup, rewriteDefined(lookup, bytes), ...)
            return MethodHandles.permuteArguments(MethodHandles.collectArguments(target, 1, REWRITE_DEFINED),
                target.type(), java.util.stream.IntStream.concat(java.util.stream.IntStream.of(0, 0), java.util.stream.IntStream.range(1, target.type().parameterCount())).toArray());
        }
        if (type == io.papermc.paper.ServerBuildInfo.class && name.equals("isBrandCompatible")) {
            return BRAND; // the other way to ask for Folia, see isFoliaOnly
        }
        return retrying(guard(target, plan(type, name, signature.parameterArray(), isStatic)), name);
    }

    /** {@code defineClass(loader, name, bytes, offset, length, ...)} with the rewritten bytes. */
    private static MethodHandle rewriteRange(final MethodHandle target) {
        final MethodType type = target.type();
        return MethodHandles.insertArguments(DEFINE, 0, target).asCollector(Object[].class, type.parameterCount()).asType(type);
    }

    private static Object define(final MethodHandle target, final Object[] args) throws Throwable {
        if (args[2] instanceof byte[] bytes && args[3] instanceof Integer from && args[4] instanceof Integer length
            && from >= 0 && length >= 0 && from <= bytes.length - length) {
            args[2] = CallRewriter.rewriteDefined(Arrays.copyOfRange(bytes, from, from + length), (ClassLoader) args[0]);
            args[3] = 0;
            args[4] = ((byte[]) args[2]).length;
        }
        return target.invokeWithArguments(args);
    }

    private static byte[] rewriteDefined(final MethodHandles.Lookup lookup, final byte[] bytes) {
        return CallRewriter.rewriteDefined(bytes, lookup.lookupClass().getClassLoader());
    }

    // What a serializable method reference to the API says about itself. It really points to a stub, see CallRewriter.

    public static int getImplMethodKind(final java.lang.invoke.SerializedLambda lambda) {
        final String[] real = CallRewriter.decode(lambda.getImplMethodName());
        return real == null ? lambda.getImplMethodKind() : Integer.parseInt(real[0]);
    }

    public static String getImplClass(final java.lang.invoke.SerializedLambda lambda) {
        final String[] real = CallRewriter.decode(lambda.getImplMethodName());
        return real == null ? lambda.getImplClass() : real[1];
    }

    public static String getImplMethodName(final java.lang.invoke.SerializedLambda lambda) {
        final String[] real = CallRewriter.decode(lambda.getImplMethodName());
        return real == null ? lambda.getImplMethodName() : real[2];
    }

    public static String getImplMethodSignature(final java.lang.invoke.SerializedLambda lambda) {
        final String[] real = CallRewriter.decode(lambda.getImplMethodName());
        return real == null ? lambda.getImplMethodSignature() : real[3];
    }

    /**
     * The first call of every shape makes the JVM generate code, which can take 10 ms in the middle of a tick. So this links one method of
     * each common shape beforehand.
     */
    static void warmUp() {
        Thread.ofPlatform().daemon().name("Polyphony warm-up").priority(Thread.MIN_PRIORITY).start(() -> {
            final Set<String> shapes = new java.util.HashSet<>();
            for (final Class<?> api : new Class<?>[] {org.bukkit.entity.Player.class, World.class, Block.class, org.bukkit.block.Sign.class, Inventory.class,
                InventoryView.class, Location.class, Chunk.class, org.bukkit.inventory.ItemStack.class, org.bukkit.scheduler.BukkitScheduler.class, org.bukkit.Server.class}) {
                for (final Method method : api.getMethods()) {
                    final boolean isStatic = Modifier.isStatic(method.getModifiers());
                    MethodType type = MethodType.methodType(method.getReturnType(), method.getParameterTypes());
                    if (!isStatic) {
                        type = type.insertParameterTypes(0, api);
                    }
                    final String owner = method.getDeclaringClass().getName();
                    if (!isApi(owner) || !shapes.add(type.erase() + " " + (plan(api, method.getName(), method.getParameterTypes(), isStatic).length == 0))) {
                        continue;
                    }
                    try {
                        link(MethodHandles.lookup(), method.getName(), type.erase(), isStatic, owner, Type.getMethodDescriptor(method)).asType(type.erase());
                    } catch (final Throwable e) {
                        // the plugin that really calls it will see the same
                    }
                }
            }
        });
    }

    /** The way the JVM names a missing method. */
    private static String describe(final String owner, final String name, final String descriptor) {
        final StringBuilder text = new StringBuilder("'").append(Type.getReturnType(descriptor).getClassName()).append(' ').append(owner).append('.').append(name).append('(');
        final Type[] params = Type.getArgumentTypes(descriptor);
        for (int i = 0; i < params.length; i++) {
            text.append(i == 0 ? "" : ", ").append(params[i].getClassName());
        }
        return text.append(")'").toString();
    }

    private static MethodHandle failing(final MethodType type, final Supplier<Error> error) {
        return MethodHandles.dropArguments(MethodHandles.insertArguments(FAIL, 0, error), 0, type.parameterList()).asType(type);
    }

    private static Object fail(final Supplier<Error> error) {
        throw error.get();
    }

    /** {@code try { enter; return target(args); } finally { exit; }} */
    private static MethodHandle guard(final MethodHandle target, final Step[] plan) {
        if (plan.length == 0) {
            return target;
        }
        final MethodType type = target.type();
        final MethodHandle enter = MethodHandles.insertArguments(ENTER, 0, (Object) plan)
            .asCollector(Object[].class, type.parameterCount())
            .asType(type.changeReturnType(Object.class));
        final Class<?> result = type.returnType();
        final MethodHandle leave = result == void.class ? LEAVE_VOID
            : LEAVE.asType(MethodType.methodType(result, Throwable.class, result, Object.class));
        final MethodHandle body = MethodHandles.dropArguments(target, 0, Object.class);
        return MethodHandles.foldArguments(MethodHandles.tryFinally(body, leave), enter);
    }

    /**
     * A background thread first tries the call as it is, which is enough for reading and sending. Only when the call turns out to need
     * paused regions it is repeated like that. The checks are at the start of what they protect, so nothing has happened yet.
     */
    private static MethodHandle retrying(final MethodHandle target, final String name) {
        if (name.equals("equals") || name.equals("hashCode") || name.equals("getClass")) {
            return target;
        }
        final MethodType type = target.type();
        final MethodHandle handler = MethodHandles.insertArguments(RETRY, 0, target)
            .asCollector(Object[].class, type.parameterCount())
            .asType(type.insertParameterTypes(0, RuntimeException.class));
        return MethodHandles.catchException(target, RuntimeException.class, handler);
    }

    private static Object retry(final MethodHandle target, final RuntimeException thrown, final Object[] args) throws Throwable {
        if (!needsPause(thrown)) {
            throw thrown;
        }
        return paused(() -> target.invokeWithArguments(args));
    }

    /** Region threaded code also answers a background thread with "not supported" or has no region data for it. */
    private static boolean needsPause(final @Nullable Throwable thrown) {
        return (thrown instanceof MainThread.NeedsPause || thrown instanceof UnsupportedOperationException || thrown instanceof NullPointerException)
            && MainThread.isBackground();
    }

    private interface Call {
        Object run() throws Throwable;
    }

    private static Object paused(final Call call) throws Throwable {
        final Throwable[] failure = new Throwable[1];
        final Object result = MainThread.callFromBackground(() -> {
            try {
                return call.run();
            } catch (final Throwable e) {
                failure[0] = e;
                return null;
            }
        });
        if (failure[0] != null) {
            throw failure[0];
        }
        return result;
    }

    private static @Nullable Object enter(final Step[] plan, final Object[] args) {
        for (final Step step : plan) {
            final Object previous = step.enter(args);
            if (previous != MISS) {
                return previous;
            }
        }
        return null;
    }

    private static Object leave(final Throwable thrown, final Object result, final Object previous) {
        MainThread.exit(previous);
        return result;
    }

    private static void leave(final Throwable thrown, final Object previous) {
        MainThread.exit(previous);
    }

    static boolean isApi(final String className) {
        return className.startsWith("org.bukkit.") || className.startsWith("io.papermc.paper.")
            || className.startsWith("com.destroystokyo.paper.") || className.startsWith("org.spigotmc.");
    }

    /** Whether a value declared as this type can be something that lives in a region. */
    private static boolean canBeBound(final Class<?> type) {
        if (type.isPrimitive() || type.isArray()) {
            return false;
        }
        for (final Class<?> bound : BOUND) {
            if (bound.isAssignableFrom(type) || type.isAssignableFrom(bound)) {
                return true;
            }
        }
        // supertypes like Nameable or CommandSender that only some implementations tie to a place
        for (final EntityType entity : EntityType.values()) {
            final Class<?> implementation = entity.getEntityClass();
            if (implementation != null && type.isAssignableFrom(implementation)) {
                return true;
            }
        }
        for (final Class<?> state : new Class<?>[] {org.bukkit.block.Chest.class, org.bukkit.block.Dispenser.class, org.bukkit.block.Sign.class, org.bukkit.block.CommandBlock.class}) {
            if (type.isAssignableFrom(state)) {
                return true;
            }
        }
        return false;
    }

    private static Step ifBound(final int index) {
        return args -> {
            if (index >= args.length) {
                return MISS;
            }
            final Object target = switch (args[index]) {
                case EntityEquipment equipment -> equipment.getHolder();
                case Pathfinder pathfinder -> pathfinder.getEntity();
                case PlayerGameConnection connection -> connection.getPlayer();
                case null, default -> args[index];
            };
            return target instanceof Entity || target instanceof Block || target instanceof BlockState || target instanceof Chunk
                || target instanceof Location || target instanceof Inventory || target instanceof InventoryView || target instanceof DoubleChest
                ? MainThread.enter(target) : MISS;
        };
    }

    private static Step[] plan(final Class<?> owner, final String name, final Class<?>[] params, final boolean isStatic) {
        // identity methods are pure; isOwnedByCurrentRegion asks about the current region, so it must not move
        if (name.equals("equals") || name.equals("hashCode") || name.equals("getClass") || name.equals("isOwnedByCurrentRegion")
            || Location.class.isAssignableFrom(owner) && PURE_LOCATION.contains(name)) {
            return NO_STEPS;
        }
        final List<Step> steps = new ArrayList<>();
        // generateTree asks the plugin before it needs the pause, and must not ask again
        if (org.bukkit.entity.Player.class.isAssignableFrom(owner) && REFUSED_LATE.contains(name)
            || org.bukkit.RegionAccessor.class.isAssignableFrom(owner) && name.equals("generateTree")) {
            steps.add(args -> {
                if (MainThread.isBackground()) {
                    throw new MainThread.NeedsPause(name);
                }
                return MISS;
            });
        }
        final int first = isStatic ? 0 : 1;
        if (!isStatic && canBeBound(owner)) {
            steps.add(ifBound(0));
        }
        // these only store values, whatever is passed to them
        final String type = owner.getName();
        if (org.bukkit.event.Event.class.isAssignableFrom(owner) || org.bukkit.inventory.ItemStack.class.isAssignableFrom(owner)
            || type.startsWith("org.bukkit.configuration.") || type.startsWith("org.bukkit.util.") || type.startsWith("org.bukkit.inventory.meta.")) {
            return steps.toArray(NO_STEPS);
        }

        final boolean accessor = !isStatic && RegionAccessor.class.isAssignableFrom(owner);
        final int world = accessor ? 0 : Arrays.asList(params).indexOf(World.class) < 0 ? -1 : first + Arrays.asList(params).indexOf(World.class);
        for (int i = 0; i < params.length; i++) {
            if (canBeBound(params[i])) {
                steps.add(ifBound(first + i));
            }
            if (world >= 0 && Position.class.isAssignableFrom(params[i]) && params[i] != Location.class) {
                final int index = first + i;
                steps.add(args -> index < args.length && args[world] instanceof World w && args[index] instanceof Position at
                    ? MainThread.enter(w, at.blockX(), at.blockZ()) : MISS);
            }
        }
        if (accessor) {
            position(steps, name, params);
        }
        if (world >= 0 && !PURE_WORLD.contains(name)) {
            steps.add(args -> world < args.length && args[world] instanceof World w ? MainThread.enter(w) : MISS);
        }
        return steps.toArray(NO_STEPS);
    }

    /** Block or chunk coordinates of a World method. The receiver is args[0]. */
    private static void position(final List<Step> steps, final String name, final Class<?>[] params) {
        final boolean chunk = name.contains("Chunk") || name.equals("getStructures");
        if (params.length >= 2 && params[0] == int.class && params[1] == int.class) {
            // (x, z) or (x, y, z); chunk methods never have a y
            final int z = !chunk && params.length >= 3 && params[2] == int.class ? 3 : 2;
            final int shift = chunk ? 4 : 0;
            steps.add(args -> z < args.length && args[0] instanceof World world && args[1] instanceof Number x && args[z] instanceof Number zed
                ? MainThread.enter(world, x.intValue() << shift, zed.intValue() << shift) : MISS);
        } else if (params.length >= 1 && params[0] == long.class && (name.contains("Chunk") || name.endsWith("AtKey"))) {
            steps.add(args -> {
                if (args.length < 2 || !(args[0] instanceof World world && args[1] instanceof Long key)) {
                    return MISS;
                }
                // see Chunk#getChunkKey and Block#getBlockKey
                return chunk ? MainThread.enter(world, (int) (long) key << 4, (int) (key >> 32) << 4)
                    : MainThread.enter(world, (int) (key << 37 >> 37), (int) (key << 10 >> 37));
            });
        } else {
            for (int i = 0; i + 2 < params.length; i++) {
                if (params[i] == double.class && params[i + 1] == double.class && params[i + 2] == double.class) {
                    final int x = i + 1;
                    steps.add(args -> x + 2 < args.length && args[0] instanceof World world && args[x] instanceof Number at && args[x + 2] instanceof Number zed
                        ? MainThread.enter(world, (int) Math.floor(at.doubleValue()), (int) Math.floor(zed.doubleValue())) : MISS);
                    return;
                }
            }
        }
    }

    /** Method.invoke as called by a plugin. */
    private static Object reflect(final MethodHandle invoke, final Method method, final Object receiver, final Object[] args) throws Throwable {
        if (method == null || !isApi(method.getDeclaringClass().getName())) {
            return (Object) invoke.invokeExact(method, receiver, args);
        }
        final boolean isStatic = Modifier.isStatic(method.getModifiers());
        final Step[] plan = REFLECTED.computeIfAbsent(method, m -> plan(m.getDeclaringClass(), m.getName(), m.getParameterTypes(), isStatic));
        Object[] all = args == null ? new Object[0] : args;
        if (!isStatic) {
            final Object[] withReceiver = new Object[all.length + 1];
            withReceiver[0] = receiver;
            System.arraycopy(all, 0, withReceiver, 1, all.length);
            all = withReceiver;
        }
        final Object[] target = all;
        try {
            return reflect(invoke, method, receiver, args, plan, target);
        } catch (final MainThread.NeedsPause e) {
            return paused(() -> reflect(invoke, method, receiver, args, plan, target));
        } catch (final java.lang.reflect.InvocationTargetException e) {
            if (!needsPause(e.getCause())) {
                throw e;
            }
            return paused(() -> reflect(invoke, method, receiver, args, plan, target));
        }
    }

    private static Object reflect(final MethodHandle invoke, final Method method, final Object receiver, final Object[] args, final Step[] plan, final Object[] all) throws Throwable {
        final Object previous = enter(plan, all);
        try {
            return (Object) invoke.invokeExact(method, receiver, args);
        } finally {
            MainThread.exit(previous);
        }
    }

    /** LambdaMetafactory.metafactory as called by a plugin itself. It only takes handles of real methods, so ours become a proxy. */
    private static CallSite metafactory(final MethodHandles.Lookup caller, final String name, final MethodType factory, final MethodType erased,
                                        final MethodHandle method, final MethodType actual) throws Throwable {
        try {
            caller.revealDirect(method);
        } catch (final IllegalArgumentException notDirect) {
            final MethodHandle proxy = MethodHandles.insertArguments(PROXY, 0, factory.returnType(), method, actual);
            return new ConstantCallSite(proxy.asCollector(Object[].class, factory.parameterCount()).asType(factory));
        }
        return java.lang.invoke.LambdaMetafactory.metafactory(caller, name, factory, erased, method, actual);
    }

    private static Object proxy(final Class<?> type, final MethodHandle method, final MethodType actual, final Object[] captured) {
        return java.lang.invoke.MethodHandleProxies.asInterfaceInstance(type, MethodHandles.insertArguments(method, 0, captured).asType(actual));
    }

    /** Lookup.findVirtual and findStatic as called by a plugin. */
    private static MethodHandle found(final MethodHandle handle, final MethodHandles.Lookup lookup, final Class<?> owner, final String name, final MethodType type) {
        return wrap(handle, owner, name, type.parameterArray(), Modifier.isStatic(lookup.revealDirect(handle).getModifiers()));
    }

    private static MethodHandle unreflected(final MethodHandle handle, final MethodHandles.Lookup lookup, final Method method) {
        return wrap(handle, method.getDeclaringClass(), method.getName(), method.getParameterTypes(), Modifier.isStatic(method.getModifiers()));
    }

    private static MethodHandle wrap(final MethodHandle handle, final Class<?> owner, final String name, final Class<?>[] params, final boolean isStatic) {
        if (!isApi(owner.getName())) {
            return handle;
        }
        final Step[] plan = plan(owner, name, params, isStatic);
        final MethodHandle guarded = retrying(guard(handle.asFixedArity(), plan), name);
        return handle.isVarargsCollector() ? guarded.asVarargsCollector(handle.type().parameterType(handle.type().parameterCount() - 1)) : guarded;
    }

    private static final java.util.Set<String> PAPER_HAS_TOO = java.util.Set.of(
        "io.papermc.paper.threadedregions.RegionizedServerInitEvent",
        "io.papermc.paper.threadedregions.EntityScheduler",
        "io.papermc.paper.threadedregions.TickRegions"
    );

    /**
     * A plugin that does not claim Folia support runs like on Paper here, so it must not take its Folia path, which often switches features
     * off. Classes that Paper has too stay visible.
     */
    private static boolean isFoliaOnly(final @Nullable String className) {
        return className != null
            && (className.startsWith("io.papermc.paper.threadedregions.") && !className.startsWith("io.papermc.paper.threadedregions.scheduler.")
                && !PAPER_HAS_TOO.contains(className.indexOf('$') < 0 ? className : className.substring(0, className.indexOf('$')))
            || className.startsWith("io.canvasmc.canvas."));
    }

    private static boolean isBrandCompatible(final io.papermc.paper.ServerBuildInfo info, final net.kyori.adventure.key.Key brand) {
        return !brand.asString().equals("papermc:folia") && info.isBrandCompatible(brand);
    }

    /** Called by rewritten code in front of a class lookup. */
    public static @Nullable String visible(final @Nullable String className) throws ClassNotFoundException {
        if (isFoliaOnly(className)) {
            throw new ClassNotFoundException(className);
        }
        return className;
    }

    /** Called by rewritten code instead of {@link Class#forName(String, boolean, ClassLoader)}. */
    public static Class<?> forName(final String className, final boolean initialize, final @Nullable ClassLoader loader) throws ClassNotFoundException {
        return Class.forName(visible(className), initialize, loader);
    }
}
