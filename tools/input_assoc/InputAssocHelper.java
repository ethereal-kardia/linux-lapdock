import java.lang.reflect.Method;
import java.util.Arrays;

/**
 * Helper executed via `CLASSPATH=/data/local/tmp/input_assoc.dex app_process / InputAssocHelper <cmd> ...`
 * to associate external input devices (e.g. Bluetooth mouse) with a virtual display.
 */
public final class InputAssocHelper {
    private static Object getInputManager() throws Exception {
        Class<?> smClass = Class.forName("android.os.ServiceManager");
        Method getService = smClass.getMethod("getService", String.class);
        Object binder = getService.invoke(null, "input");
        if (binder == null) {
            throw new IllegalStateException("ServiceManager.getService(\"input\") returned null");
        }
        Class<?> ibinderClass = Class.forName("android.os.IBinder");
        Class<?> stubClass = Class.forName("android.hardware.input.IInputManager$Stub");
        Method asInterface = stubClass.getMethod("asInterface", ibinderClass);
        Object im = asInterface.invoke(null, binder);
        if (im == null) {
            throw new IllegalStateException("IInputManager.Stub.asInterface returned null");
        }
        return im;
    }

    private static Method findMethod(Object target, String[] names, Class<?>... paramTypes) throws NoSuchMethodException {
        Class<?> cls = target.getClass();
        for (String name : names) {
            try {
                return cls.getMethod(name, paramTypes);
            } catch (NoSuchMethodException ignored) {
                // try next candidate
            }
        }
        throw new NoSuchMethodException("None of " + Arrays.toString(names) + " found on " + cls.getName());
    }

    private static void listMethods(Object im) {
        for (Method m : im.getClass().getMethods()) {
            String name = m.getName();
            if (name.contains("Association") || name.contains("UniqueId") || name.contains("Display")) {
                System.out.println(name + "(" + Arrays.toString(m.getParameterTypes()) + ") -> " + m.getReturnType().getSimpleName());
            }
        }
    }

    private static void usage() {
        System.err.println("Usage:");
        System.err.println("  InputAssocHelper list-methods");
        System.err.println("  InputAssocHelper add-desc <descriptor> <displayUniqueId>");
        System.err.println("  InputAssocHelper remove-desc <descriptor>");
        System.err.println("  InputAssocHelper add-port <inputPort> <displayUniqueId>");
        System.err.println("  InputAssocHelper remove-port <inputPort>");
    }

    public static void main(String[] args) {
        if (args.length < 1) {
            usage();
            System.exit(2);
        }
        try {
            Object im = getInputManager();
            String cmd = args[0];
            switch (cmd) {
                case "list-methods":
                    listMethods(im);
                    break;
                case "add-desc":
                    if (args.length != 3) {
                        usage();
                        System.exit(2);
                    }
                    findMethod(im, new String[]{"addUniqueIdAssociationByDescriptor"}, String.class, String.class)
                            .invoke(im, args[1], args[2]);
                    System.out.println("OK: addUniqueIdAssociationByDescriptor(" + args[1] + ", " + args[2] + ")");
                    break;
                case "remove-desc":
                    if (args.length != 2) {
                        usage();
                        System.exit(2);
                    }
                    findMethod(im, new String[]{"removeUniqueIdAssociationByDescriptor"}, String.class)
                            .invoke(im, args[1]);
                    System.out.println("OK: removeUniqueIdAssociationByDescriptor(" + args[1] + ")");
                    break;
                case "add-port":
                    if (args.length != 3) {
                        usage();
                        System.exit(2);
                    }
                    findMethod(im, new String[]{"addUniqueIdAssociationByPort", "addUniqueIdAssociation"}, String.class, String.class)
                            .invoke(im, args[1], args[2]);
                    System.out.println("OK: addUniqueIdAssociationByPort(" + args[1] + ", " + args[2] + ")");
                    break;
                case "remove-port":
                    if (args.length != 2) {
                        usage();
                        System.exit(2);
                    }
                    findMethod(im, new String[]{"removeUniqueIdAssociationByPort", "removeUniqueIdAssociation"}, String.class)
                            .invoke(im, args[1]);
                    System.out.println("OK: removeUniqueIdAssociationByPort(" + args[1] + ")");
                    break;
                default:
                    usage();
                    System.exit(2);
            }
        } catch (Throwable t) {
            t.printStackTrace(System.err);
            System.exit(1);
        }
    }
}