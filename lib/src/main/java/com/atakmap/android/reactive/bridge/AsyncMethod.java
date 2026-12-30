package com.atakmap.android.reactive.bridge;

import android.webkit.JavascriptInterface;

import com.atakmap.android.reactive.AsyncBridgeMethod;

import org.json.JSONArray;
import org.json.JSONException;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One {@link AsyncBridgeMethod} of a custom bridge: finds and checks them, reads the
 * page's arguments and writes the result as a JS literal. Uses no Android code
 * beyond an annotation, so it can be unit tested on the JVM.
 */
public final class AsyncMethod {

    static final long MAX_TIMEOUT_MILLIS = 600_000;

    private static final List<Class<?>> PARAMETER_TYPES = Arrays.asList(String.class,
            boolean.class, byte.class, short.class, int.class, long.class, float.class,
            double.class, Boolean.class, Byte.class, Short.class, Integer.class, Long.class,
            Float.class, Double.class);
    private static final List<Class<?>> EXTRA_RETURN_TYPES =
            Arrays.asList(void.class, char.class, Character.class);

    /** For errors and the log: {@code _store.load}. */
    final String label;
    final long timeoutMillis;
    private final Object bridge;
    private final Method method;
    private final Class<?>[] parameters;

    private AsyncMethod(String label, Object bridge, Method method, long timeoutMillis) {
        this.label = label;
        this.bridge = bridge;
        this.method = method;
        this.parameters = method.getParameterTypes();
        this.timeoutMillis = timeoutMillis;
    }

    /**
     * The async methods of {@code bridge}, by name.
     *
     * @throws IllegalArgumentException if one breaks the rules on {@link AsyncBridgeMethod}
     */
    public static Map<String, AsyncMethod> of(String jsName, Object bridge) {
        Set<String> blocking = new HashSet<>();
        for (Method m : bridge.getClass().getMethods()) {
            if (m.isAnnotationPresent(JavascriptInterface.class)) blocking.add(m.getName());
        }

        Map<String, AsyncMethod> found = new LinkedHashMap<>();
        Set<String> overridden = new HashSet<>();
        for (Class<?> c = bridge.getClass(); c != null; c = c.getSuperclass()) {
            for (Method m : declaredMethods(c)) {
                // The compiler's own copies, which carry the annotation too.
                if (m.isSynthetic()) continue;
                boolean first = overridden.add(m.getName() + Arrays.toString(m.getParameterTypes()));
                AsyncBridgeMethod mark = m.getAnnotation(AsyncBridgeMethod.class);
                if (mark == null || !first) continue;

                String label = jsName + "." + m.getName();
                String problem = problem(m, mark);
                if (blocking.contains(m.getName())) {
                    problem = "also has @JavascriptInterface, or shares its name with a method"
                            + " that does, so the page would get the blocking one";
                } else if (found.containsKey(m.getName())) {
                    problem = "is overloaded; give each async method its own name";
                }
                if (problem != null) {
                    throw new IllegalArgumentException("@AsyncBridgeMethod " + label + " ("
                            + bridge.getClass().getName() + ") " + problem);
                }
                // A public method of a class that is not public.
                m.setAccessible(true);
                found.put(m.getName(), new AsyncMethod(label, bridge, m, mark.timeoutMillis()));
            }
        }
        return Collections.unmodifiableMap(found);
    }

    /** getDeclaredMethods() fails if a private method names a class this Android version lacks. */
    private static Method[] declaredMethods(Class<?> c) {
        try {
            return c.getDeclaredMethods();
        } catch (NoClassDefFoundError e) {
            return c.getMethods();
        }
    }

    private static String problem(Method m, AsyncBridgeMethod mark) {
        if (!Modifier.isPublic(m.getModifiers())) return "must be public";
        if (Modifier.isStatic(m.getModifiers())) return "must not be static";
        // Setting __proto__ replaces the prototype, and await calls an object's then().
        if (m.getName().equals("__proto__") || m.getName().equals("then")) {
            return "has a name JavaScript gives a meaning of its own";
        }
        if (mark.timeoutMillis() < 1 || mark.timeoutMillis() > MAX_TIMEOUT_MILLIS) {
            return "has timeoutMillis " + mark.timeoutMillis() + "; it must be from 1 to "
                    + MAX_TIMEOUT_MILLIS;
        }
        for (Class<?> type : m.getParameterTypes()) {
            if (!PARAMETER_TYPES.contains(type)) {
                return "takes a " + type.getName() + "; pass it as JSON in a String";
            }
        }
        Class<?> type = m.getReturnType();
        if (!PARAMETER_TYPES.contains(type) && !EXTRA_RETURN_TYPES.contains(type)) {
            return "returns a " + type.getName() + "; return it as JSON in a String";
        }
        return null;
    }

    /**
     * The page's arguments, converted to the method's parameter types.
     *
     * @param json a JSON array of strings, numbers, booleans and nulls
     * @throws IllegalArgumentException if they don't fit; the message is for the page
     */
    Object[] arguments(String json) {
        try {
            JSONArray values = new JSONArray(json);
            if (values.length() != parameters.length) {
                throw new IllegalArgumentException(label + " takes " + parameters.length
                        + " argument(s), got " + values.length());
            }
            Object[] args = new Object[parameters.length];
            for (int i = 0; i < args.length; i++) {
                Object value = values.isNull(i) ? null : values.get(i);
                if (value == null && !parameters[i].isPrimitive()) continue;
                args[i] = convert(value, parameters[i]);
                if (args[i] == null) {
                    throw new IllegalArgumentException(label + ": argument " + (i + 1)
                            + " does not fit " + parameters[i].getSimpleName());
                }
            }
            return args;
        } catch (JSONException e) {
            throw new IllegalArgumentException(label + ": the arguments are not a JSON array");
        }
    }

    /** {@code value} as {@code type}, or null if it does not fit. Fractions are cut off for integers. */
    static Object convert(Object value, Class<?> type) {
        if (type == String.class) return value instanceof String ? value : null;
        if (type == boolean.class || type == Boolean.class) {
            return value instanceof Boolean ? value : null;
        }
        if (!(value instanceof Number)) return null;
        double d = ((Number) value).doubleValue();
        // Android's JSON parser accepts NaN and Infinity.
        if (Double.isNaN(d) || Double.isInfinite(d)) return null;
        if (type == double.class || type == Double.class) return d;
        if (type == float.class || type == Float.class) {
            return Float.isInfinite((float) d) ? null : (float) d;
        }
        // (long) d stops at the ends of long's range. 2^63 is the first double past it.
        if (d < Long.MIN_VALUE || d >= 0x1p63) return null;
        long n = value instanceof Long ? (Long) value : (long) d;
        if (type == long.class || type == Long.class) return n;
        if (type == int.class || type == Integer.class) return n == (int) n ? (int) n : null;
        if (type == short.class || type == Short.class) return n == (short) n ? (short) n : null;
        return n == (byte) n ? (byte) n : null;
    }

    /** Runs the method. @return its result as a JS literal. @throws Throwable what it threw */
    String invoke(Object[] args) throws Throwable {
        Object value;
        try {
            value = method.invoke(bridge, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
        if (method.getReturnType() == void.class) return "undefined";
        if (value instanceof String || value instanceof Character) {
            return JsStrings.quote(value.toString());
        }
        // Java writes null, numbers (NaN and Infinity too) and booleans as JS does.
        return String.valueOf(value);
    }
}
