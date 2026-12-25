package io.canvasmc.canvas.compat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodTooLargeException;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Turns every API call of a legacy plugin class into an invokedynamic linked by {@link CallSites}, so no API method can be forgotten.
 *
 * <p>Class files older than 51 cannot hold invokedynamic. Instead of upgrading them (new frames, jsr inlining) the call becomes a
 * same-shaped invokestatic to a generated companion class, which holds the invokedynamic.
 */
public final class CallRewriter {
    private CallRewriter() {}

    private static final String SUFFIX = "$$CanvasCalls";
    private static final String CALL_SITES = "io/canvasmc/canvas/compat/CallSites";
    private static final String INTERNALS = "io/canvasmc/canvas/compat/Internals";
    private static final Handle BOOTSTRAP = new Handle(Opcodes.H_INVOKESTATIC, "io/canvasmc/canvas/compat/CallSites", "bootstrap",
        "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;ILjava/lang/String;Ljava/lang/String;)Ljava/lang/invoke/CallSite;", false);

    private static final String URL_LOADER = "java/net/URLClassLoader";
    private static final String OUR_URL_LOADER = "io/canvasmc/canvas/compat/RewritingURLClassLoader";
    private static final String SERIALIZED = "java/lang/invoke/SerializedLambda";

    /** Whether classes of a loader with this parent can call what the rewritten code needs. One that hides the server cannot use the API either. */
    static boolean canCallUs(final @Nullable ClassLoader loader) {
        try {
            return Class.forName(CallSites.class.getName(), false, loader) == CallSites.class;
        } catch (final ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /** For classes that a plugin defines itself, from any of its class loaders. */
    static byte[] rewriteDefined(final byte[] bytes, final @Nullable ClassLoader loader) {
        // classes older than Java 7 would need a second class next to them
        return bytes.length < 8 || ((bytes[6] & 0xFF) << 8 | bytes[7] & 0xFF) < Opcodes.V1_7 || !canCallUs(loader) ? bytes
            : rewrite(bytes, (_, _) -> { throw new IllegalStateException("Class is too large"); });
    }

    private record Call(boolean isStatic, String owner, String name, String desc) {
        /** The descriptor of a static method doing this call: receiver first. */
        String flat() {
            return this.isStatic ? this.desc : "(L" + this.owner + ";" + this.desc.substring(1);
        }
    }

    /** @param desc the stub's own descriptor, which its invokedynamic may widen */
    private record Stub(String name, String desc, Call call) {}

    /**
     * @param define receives the companion class, which has to be defined in the same loader as the returned class
     * @return the rewritten class, or {@code bytes} itself if nothing had to change
     */
    public static byte[] rewrite(final byte[] bytes, final BiConsumer<String, byte[]> define) {
        try {
            final ClassReader reader = new ClassReader(bytes);
            final int major = reader.readUnsignedShort(6);
            try {
                return rewrite(reader, bytes, major < Opcodes.V1_7, define);
            } catch (final MethodTooLargeException e) {
                // the companion route does not grow any method
                return rewrite(reader, bytes, true, define);
            }
        } catch (final RuntimeException e) {
            // Loading it unchanged fails later with a thread check, which is better than failing the plugin here
            Logger.getLogger("Compatibility").log(Level.SEVERE, "Could not rewrite a plugin class for region threading", e);
            return bytes;
        }
    }

    private static byte[] rewrite(final ClassReader reader, final byte[] original, final boolean useCompanion, final BiConsumer<String, byte[]> define) {
        final String self = reader.getClassName();
        final boolean isInterface = (reader.getAccess() & Opcodes.ACC_INTERFACE) != 0;
        // private interface methods, needed for method references, exist since 52
        final boolean canStubRefs = !useCompanion && (!isInterface || reader.readUnsignedShort(6) >= Opcodes.V1_8);
        final List<Stub> calls = new ArrayList<>();
        final List<Stub> refs = new ArrayList<>();
        final boolean[] changed = {false};
        final ClassWriter writer = new ClassWriter(reader, 0);

        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public void visit(final int version, final int access, final String name, final String signature, final String superName, final String[] interfaces) {
                changed[0] |= URL_LOADER.equals(superName);
                super.visit(version, access, name, signature, URL_LOADER.equals(superName) ? OUR_URL_LOADER : superName, interfaces);
            }

            @Override
            public MethodVisitor visitMethod(final int access, final String name, final String desc, final String signature, final String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9, super.visitMethod(access, name, desc, signature, exceptions)) {
                    @Override
                    public void visitMethodInsn(final int opcode, final String owner, final String method, final String methodDesc, final boolean itf) {
                        if (owner.equals(URL_LOADER) && (opcode == Opcodes.INVOKESPECIAL || opcode == Opcodes.INVOKESTATIC && method.equals("newInstance"))) {
                            // new URLClassLoader(...), and super.method(...) in a subclass
                            changed[0] = true;
                            super.visitMethodInsn(opcode, OUR_URL_LOADER, method, methodDesc, itf);
                            return;
                        }
                        if (owner.equals(SERIALIZED) && method.startsWith("getImpl")) {
                            changed[0] = true;
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, CALL_SITES, method, "(L" + SERIALIZED + ";" + methodDesc.substring(1), false);
                            return;
                        }
                        if (!useCompanion && definesClass(method, methodDesc) && opcode != Opcodes.INVOKESTATIC) {
                            changed[0] = true;
                            // through this class, which may call the protected method of its superclass
                            emit(this.mv, new Call(false, opcode == Opcodes.INVOKESPECIAL ? self : owner, method, methodDesc));
                            return;
                        }
                        if (owner.equals("java/util/concurrent/locks/LockSupport") && method.equals("unpark")) {
                            changed[0] = true;
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, INTERNALS, method, methodDesc, false);
                            return;
                        }
                        if (owner.equals("java/lang/Thread")) {
                            if (method.equals("currentThread") || method.equals("getAllStackTraces")) {
                                changed[0] = true;
                                super.visitMethodInsn(Opcodes.INVOKESTATIC, INTERNALS, method, methodDesc, false);
                                return;
                            }
                            if (opcode == Opcodes.INVOKEVIRTUAL && Internals.THREAD_METHODS.contains(method)) {
                                changed[0] = true;
                                super.visitMethodInsn(Opcodes.INVOKESTATIC, INTERNALS, method, "(Ljava/lang/Thread;" + methodDesc.substring(1), false);
                                return;
                            }
                        }
                        if (hidesFolia(owner, method, methodDesc)) {
                            changed[0] = true;
                            if (methodDesc.startsWith("(Ljava/lang/String;ZLjava/lang/ClassLoader;)")) {
                                super.visitMethodInsn(Opcodes.INVOKESTATIC, CALL_SITES, "forName", methodDesc, false);
                                return;
                            }
                            // the caller matters for these, so only look at the name, which is on top of the stack
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, CALL_SITES, "visible", "(Ljava/lang/String;)Ljava/lang/String;", false);
                        }
                        if (opcode == Opcodes.INVOKESPECIAL || !shouldRewrite(owner, method)) {
                            super.visitMethodInsn(opcode, owner, method, methodDesc, itf);
                            return;
                        }
                        changed[0] = true;
                        final Call call = new Call(opcode == Opcodes.INVOKESTATIC, owner, method, methodDesc);
                        if (useCompanion) {
                            final String stub = "h" + calls.size();
                            calls.add(new Stub(stub, call.flat(), call));
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, self + SUFFIX, stub, call.flat(), false);
                        } else {
                            emit(this.mv, call);
                        }
                    }

                    @Override
                    public void visitTypeInsn(final int opcode, final String type) {
                        final boolean loader = opcode == Opcodes.NEW && type.equals(URL_LOADER);
                        changed[0] |= loader;
                        super.visitTypeInsn(opcode, loader ? OUR_URL_LOADER : type);
                    }

                    @Override
                    public void visitLdcInsn(final Object value) {
                        super.visitLdcInsn(canStubRefs && value instanceof Handle handle && isRewritten(handle) ? this.reference(handle, null, false) : value);
                    }

                    /** A method of this class that makes the call, as there is no call instruction to replace. */
                    private Handle reference(final Handle handle, final @Nullable String indyDesc, final boolean serializable) {
                        final Call call = new Call(handle.getTag() == Opcodes.H_INVOKESTATIC, handle.getOwner(), handle.getName(), handle.getDesc());
                        final String stub = REFERENCE + refs.size() + (serializable ? "$" + encode(handle) : "");
                        // LambdaMetafactory wants the captured values of a static method to match exactly
                        final Type[] params = Type.getArgumentTypes(call.flat());
                        final Type[] captured = indyDesc == null ? new Type[0] : Type.getArgumentTypes(indyDesc);
                        System.arraycopy(captured, 0, params, 0, captured.length);
                        final String desc = Type.getMethodDescriptor(Type.getReturnType(call.desc), params);
                        refs.add(new Stub(stub, desc, call));
                        changed[0] = true;
                        return new Handle(Opcodes.H_INVOKESTATIC, self, stub, desc, isInterface);
                    }

                    @Override
                    public void visitFieldInsn(final int opcode, final String owner, final String field, final String fieldDesc) {
                        if (!Internals.isMovedField(owner, field, fieldDesc)) {
                            super.visitFieldInsn(opcode, owner, field, fieldDesc);
                            return;
                        }
                        changed[0] = true;
                        final String level = "Lnet/minecraft/world/level/Level;";
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, INTERNALS, field,
                            opcode == Opcodes.GETFIELD ? "(" + level + ")" + fieldDesc : "(" + level + fieldDesc + ")V", false);
                    }

                    @Override
                    public void visitInvokeDynamicInsn(final String indyName, final String indyDesc, final Handle bsm, final Object... args) {
                        if (canStubRefs && bsm.getOwner().equals("java/lang/invoke/LambdaMetafactory")) {
                            // a method reference such as Player::teleport has no call instruction to replace, so give it one
                            for (int i = 0; i < args.length; i++) {
                                if (args[i] instanceof Handle handle && isRewritten(handle)) {
                                    args[i] = this.reference(handle, indyDesc, bsm.getName().equals("altMetafactory"));
                                }
                            }
                        }
                        super.visitInvokeDynamicInsn(indyName, indyDesc, bsm, args);
                    }
                };
            }

            @Override
            public void visitEnd() {
                for (final Stub ref : refs) {
                    stub(this.cv, Opcodes.ACC_PRIVATE, ref);
                }
                super.visitEnd();
            }
        }, 0);

        if (!changed[0]) {
            return original;
        }
        final byte[] result = writer.toByteArray();
        if (!calls.isEmpty()) {
            final ClassWriter companion = new ClassWriter(0);
            companion.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC | Opcodes.ACC_SUPER,
                self + SUFFIX, null, "java/lang/Object", null);
            for (final Stub call : calls) {
                stub(companion, Opcodes.ACC_PUBLIC, call);
            }
            companion.visitEnd();
            define.accept((self + SUFFIX).replace('/', '.'), companion.toByteArray());
        }
        return result;
    }

    private static final String REFERENCE = "canvas$ref$";

    /** Puts what a method reference really is into the name of its stub, so that {@link java.lang.invoke.SerializedLambda} can still tell. */
    private static String encode(final Handle handle) {
        final String text = handle.getTag() + " " + handle.getOwner() + " " + handle.getName() + " " + handle.getDesc();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    /** @return tag, owner, name and descriptor, or null if the method is not such a stub */
    static String @Nullable [] decode(final String method) {
        final int start = method.startsWith(REFERENCE) ? method.indexOf('$', REFERENCE.length()) : -1;
        return start < 0 ? null : new String(Base64.getUrlDecoder().decode(method.substring(start + 1)), StandardCharsets.UTF_8).split(" ");
    }

    private static boolean isRewritten(final Handle handle) {
        return isCall(handle.getTag()) && shouldRewrite(handle.getOwner(), handle.getName());
    }

    /** ClassLoader.defineClass with an array, and the two methods of Lookup. */
    private static boolean definesClass(final String name, final String desc) {
        return name.equals("defineClass") && (desc.startsWith("(Ljava/lang/String;[BII") || desc.equals("([B)Ljava/lang/Class;"))
            || name.equals("defineHiddenClass") && desc.startsWith("([BZ");
    }

    private static boolean isCall(final int tag) {
        return tag == Opcodes.H_INVOKEVIRTUAL || tag == Opcodes.H_INVOKEINTERFACE || tag == Opcodes.H_INVOKESTATIC;
    }

    /** Lookups of a class by name. Plugins use them to find out whether they are on Folia. */
    private static boolean hidesFolia(final String owner, final String name, final String desc) {
        return owner.equals("java/lang/Class") && name.equals("forName") && desc.startsWith("(Ljava/lang/String;")
            || name.equals("loadClass") && desc.equals("(Ljava/lang/String;)Ljava/lang/Class;") && owner.endsWith("ClassLoader");
    }

    private static boolean shouldRewrite(final String owner, final String name) {
        return !name.equals("<init>") && (CallSites.isApi(owner.replace('/', '.'))
            // reflection would otherwise reach the API without passing through a call site
            || owner.equals("java/lang/reflect/Method") && name.equals("invoke")
            // needs the handle of a real method, which the lookups below no longer give
            || owner.equals("java/lang/invoke/LambdaMetafactory") && name.equals("metafactory")
            || owner.equals("java/lang/invoke/MethodHandles$Lookup") && (name.equals("findVirtual") || name.equals("findStatic") || name.equals("unreflect")));
    }

    private static void stub(final ClassVisitor visitor, final int visibility, final Stub stub) {
        final String desc = stub.desc;
        final MethodVisitor method = visitor.visitMethod(visibility | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, stub.name, desc, null, null);
        method.visitCode();
        int slot = 0;
        for (final Type type : Type.getArgumentTypes(desc)) {
            method.visitVarInsn(type.getOpcode(Opcodes.ILOAD), slot);
            slot += type.getSize();
        }
        emit(method, stub.call);
        final Type result = Type.getReturnType(desc);
        method.visitInsn(result.getOpcode(Opcodes.IRETURN));
        method.visitMaxs(Math.max(slot, result.getSize()), slot);
        method.visitEnd();
    }

    private static void emit(final MethodVisitor method, final Call call) {
        // Types are erased so that linking never fails on a class this server does not have
        final Type[] args = Type.getArgumentTypes(call.flat());
        for (int i = 0; i < args.length; i++) {
            args[i] = erase(args[i]);
        }
        final Type result = Type.getReturnType(call.desc);
        method.visitInvokeDynamicInsn(call.name, Type.getMethodDescriptor(erase(result), args), BOOTSTRAP, call.isStatic ? 1 : 0, call.owner, call.desc);
        if (!erase(result).equals(result)) {
            method.visitTypeInsn(Opcodes.CHECKCAST, result.getInternalName());
        }
    }

    private static Type erase(final Type type) {
        return type.getSort() == Type.OBJECT || type.getSort() == Type.ARRAY ? Type.getType(Object.class) : type;
    }
}
