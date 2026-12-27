/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.bt;

import androidx.annotation.Keep;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.invoke.MethodType;

/**
 * Минимальный обход hidden-API фильтра для вызова скрытого метода (requestLeConnectionUpdate).
 * Идея и раскладка ART-полей — LSPosed AndroidHiddenApiBypass (Apache-2.0).
 * Используются stub-классы с той же раскладкой полей, что у ART (java.lang.Class,
 * java.lang.reflect.Executable, java.lang.invoke.MethodHandle), и sun.misc.Unsafe.
 */
final class HiddenApi {
    private static final Object UNSAFE;
    private static final Method GET_LONG;
    private static final Method GET_INT;
    private static final Method PUT_LONG;
    private static final long METHOD_OFFSET;
    private static final long METHODS_OFFSET;
    private static final long ART_METHOD_SIZE;
    private static final long ART_METHOD_BIAS;

    static {
        try {
            Method forName = Class.class.getDeclaredMethod("forName", String.class);
            Method getDeclaredMethod = Class.class.getDeclaredMethod(
                    "getDeclaredMethod", String.class, Class[].class);

            Class<?> unsafeClass = (Class<?>) forName.invoke(null, "sun.misc.Unsafe");
            Method getUnsafe = (Method) getDeclaredMethod.invoke(unsafeClass, "getUnsafe",
                    (Object) null);
            Object unsafe = getUnsafe.invoke(null);

            Method getLong = (Method) getDeclaredMethod.invoke(unsafeClass, "getLong",
                    new Class[]{Object.class, long.class});
            Method getInt = (Method) getDeclaredMethod.invoke(unsafeClass, "getInt",
                    new Class[]{Object.class, long.class});
            Method putLong = (Method) getDeclaredMethod.invoke(unsafeClass, "putLong",
                    new Class[]{Object.class, long.class, long.class});
            Method objectFieldOffset = (Method) getDeclaredMethod.invoke(unsafeClass,
                    "objectFieldOffset", new Class[]{Field.class});

            long methodOffset = (Long) objectFieldOffset.invoke(unsafe,
                    StubExecutable.class.getDeclaredField("artMethod"));
            long methodsOffset = (Long) objectFieldOffset.invoke(unsafe,
                    StubClass.class.getDeclaredField("methods"));
            long artOffset = (Long) objectFieldOffset.invoke(unsafe,
                    StubMethodHandle.class.getDeclaredField("artFieldOrMethod"));

            Method a = NeverCall.class.getDeclaredMethod("a");
            Method b = NeverCall.class.getDeclaredMethod("b");
            a.setAccessible(true);
            b.setAccessible(true);
            MethodHandle mhA = MethodHandles.lookup().unreflect(a);
            MethodHandle mhB = MethodHandles.lookup().unreflect(b);
            long aAddr = (Long) getLong.invoke(unsafe, mhA, artOffset);
            long bAddr = (Long) getLong.invoke(unsafe, mhB, artOffset);
            long classMethods = (Long) getLong.invoke(unsafe, NeverCall.class, methodsOffset);
            long artSize = bAddr - aAddr;
            long artBias = aAddr - classMethods - artSize;

            UNSAFE = unsafe;
            GET_LONG = getLong;
            GET_INT = getInt;
            PUT_LONG = putLong;
            METHOD_OFFSET = methodOffset;
            METHODS_OFFSET = methodsOffset;
            ART_METHOD_SIZE = artSize;
            ART_METHOD_BIAS = artBias;
        } catch (Throwable t) {
            throw new ExceptionInInitializerError(t);
        }
    }

    private HiddenApi() {
    }

    static Object invoke(Class<?> clazz, Object thiz, String methodName, Object... args)
            throws Throwable {
        Method stub = InvokeStub.class.getDeclaredMethod("invoke", Object[].class);
        stub.setAccessible(true);
        long methods = (Long) GET_LONG.invoke(UNSAFE, clazz, METHODS_OFFSET);
        if (methods == 0) {
            throw new NoSuchMethodException(clazz.getName() + "." + methodName);
        }
        int count = (Integer) GET_INT.invoke(UNSAFE, methods, 0L);
        for (int i = 0; i < count; i++) {
            long artMethod = methods + i * ART_METHOD_SIZE + ART_METHOD_BIAS;
            PUT_LONG.invoke(UNSAFE, stub, METHOD_OFFSET, artMethod);
            if (!methodName.equals(stub.getName())) {
                continue;
            }
            Class<?>[] params = stub.getParameterTypes();
            if (matches(params, args)) {
                return stub.invoke(thiz, args);
            }
        }
        throw new NoSuchMethodException(clazz.getName() + "." + methodName);
    }

    private static boolean matches(Class<?>[] params, Object[] args) {
        if (params.length != args.length) {
            return false;
        }
        for (int i = 0; i < params.length; i++) {
            if (params[i].isPrimitive()) {
                if (params[i] == int.class && !(args[i] instanceof Integer)) return false;
                if (params[i] == long.class && !(args[i] instanceof Long)) return false;
                if (params[i] == short.class && !(args[i] instanceof Short)) return false;
                if (params[i] == byte.class && !(args[i] instanceof Byte)) return false;
                if (params[i] == char.class && !(args[i] instanceof Character)) return false;
                if (params[i] == boolean.class && !(args[i] instanceof Boolean)) return false;
                if (params[i] == float.class && !(args[i] instanceof Float)) return false;
                if (params[i] == double.class && !(args[i] instanceof Double)) return false;
            } else if (args[i] != null && !params[i].isInstance(args[i])) {
                return false;
            }
        }
        return true;
    }

    @Keep
    private static class StubAccessibleObject {
        @Keep
        private boolean override;
    }

    @Keep
    private static final class StubExecutable extends StubAccessibleObject {
        @Keep
        private StubClass declaringClass;
        @Keep
        private StubClass declaringClassOfOverriddenMethod;
        @Keep
        private Object[] parameters;
        @Keep
        private long artMethod;
        @Keep
        private int accessFlags;
    }

    @Keep
    private static final class StubMethodHandle {
        @Keep
        private final MethodType type = null;
        @Keep
        private MethodType nominalType;
        @Keep
        private StubMethodHandle cachedSpreadInvoker;
        @Keep
        protected final int handleKind = 0;
        @Keep
        protected final long artFieldOrMethod = 0;
    }

    @Keep
    private static final class StubClass {
        @Keep
        private transient int accessFlags;
        @Keep
        private transient int classFlags;
        @Keep
        private transient ClassLoader classLoader;
        @Keep
        private transient int classSize;
        @Keep
        private transient int clinitThreadIdOrHash;
        @Keep
        private transient StubClass componentType;
        @Keep
        private transient Object dexCache;
        @Keep
        private transient int dexClassDefIndex;
        @Keep
        private transient int dexTypeIndex;
        @Keep
        private transient Object extData;
        @Keep
        private transient long fields;
        @Keep
        private transient Object[] ifTable;
        @Keep
        private transient long methods;
        @Keep
        private transient String name;
        @Keep
        private transient int numReferenceInstanceFields;
        @Keep
        private transient int numReferenceStaticFields;
        @Keep
        private transient int objectSize;
        @Keep
        private transient int objectSizeAllocFastPath;
        @Keep
        private transient int primitiveType;
        @Keep
        private transient int referenceInstanceOffsets;
        @Keep
        private transient int status;
        @Keep
        private transient StubClass superClass;
        @Keep
        private transient Object vtable;
    }

    @Keep
    static final class NeverCall {
        @Keep
        private static void a() {
        }

        @Keep
        private static void b() {
        }
    }

    @Keep
    static final class InvokeStub {
        @Keep
        private static Object invoke(Object[] args) {
            throw new IllegalStateException("Failed to invoke hidden method");
        }
    }
}
