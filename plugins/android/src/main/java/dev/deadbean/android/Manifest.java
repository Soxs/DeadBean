package dev.deadbean.android;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/** What an app says about itself: its name, what it may do, and where it can be entered. */
final class Manifest {
    /** Permissions a user should know about, in words. */
    private static final Map<String, String> NOTABLE = Map.ofEntries(Map.entry("READ_SMS", "read text messages"), Map.entry("SEND_SMS", "send text messages"), Map.entry("RECEIVE_SMS", "receive text messages"),
            Map.entry("READ_CONTACTS", "read contacts"), Map.entry("WRITE_CONTACTS", "change contacts"), Map.entry("READ_CALL_LOG", "see who was called"), Map.entry("CALL_PHONE", "make calls"),
            Map.entry("RECORD_AUDIO", "use the microphone"), Map.entry("CAMERA", "use the camera"), Map.entry("ACCESS_FINE_LOCATION", "know the exact location"),
            Map.entry("ACCESS_BACKGROUND_LOCATION", "know the location at any time"), Map.entry("ACCESS_COARSE_LOCATION", "know the rough location"), Map.entry("SYSTEM_ALERT_WINDOW", "draw over other apps"),
            Map.entry("BIND_ACCESSIBILITY_SERVICE", "see and control the screen"), Map.entry("REQUEST_INSTALL_PACKAGES", "install other apps"), Map.entry("MANAGE_EXTERNAL_STORAGE", "reach all files"),
            Map.entry("READ_EXTERNAL_STORAGE", "read shared files"), Map.entry("WRITE_EXTERNAL_STORAGE", "change shared files"), Map.entry("RECEIVE_BOOT_COMPLETED", "start with the device"),
            Map.entry("QUERY_ALL_PACKAGES", "see which apps are installed"), Map.entry("BIND_DEVICE_ADMIN", "administer the device"), Map.entry("PACKAGE_USAGE_STATS", "see which apps are used"),
            Map.entry("BIND_NOTIFICATION_LISTENER_SERVICE", "read notifications"), Map.entry("INTERNET", "use the network"));

    private final Element root;

    private Manifest(Element root) {
        this.root = root;
    }

    /** @throws IllegalArgumentException when the text is not a manifest */
    static Manifest parse(String xml) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            // The file comes from strangers. It must not make this program load anything.
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Document document = factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
            if (!document.getDocumentElement().getTagName().equals("manifest")) {
                throw new IllegalArgumentException("This is not an Android manifest");
            }
            return new Manifest(document.getDocumentElement());
        } catch (ParserConfigurationException | SAXException | IOException e) {
            throw new IllegalArgumentException("The manifest is damaged: " + e.getMessage(), e);
        }
    }

    private static List<Element> children(Element parent, String... names) {
        List<Element> found = new ArrayList<>();
        for (Node child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element && List.of(names).contains(element.getTagName())) {
                found.add(element);
            }
        }
        return found;
    }

    private static String attribute(Element element, String name) {
        return element.getAttribute("android:" + name);
    }

    private String fullName(String name) {
        String pack = root.getAttribute("package");
        return name.startsWith(".") ? pack + name : name.contains(".") ? name : pack + "." + name;
    }

    List<String> permissions() {
        return children(root, "uses-permission", "uses-permission-sdk-23").stream().map(element -> attribute(element, "name")).distinct().sorted().toList();
    }

    /** The activities with an icon among the installed apps. */
    List<String> launchers() {
        List<String> found = new ArrayList<>();
        for (Element application : children(root, "application")) {
            for (Element activity : children(application, "activity", "activity-alias")) {
                for (Element filter : children(activity, "intent-filter")) {
                    boolean main = children(filter, "action").stream().anyMatch(action -> attribute(action, "name").equals("android.intent.action.MAIN"));
                    boolean launcher = children(filter, "category").stream().anyMatch(category -> attribute(category, "name").matches("android\\.intent\\.category\\.(LEANBACK_)?LAUNCHER"));
                    if (main && launcher) {
                        found.add(fullName(attribute(activity, activity.getTagName().equals("activity") ? "name" : "targetActivity")));
                    }
                }
            }
        }
        return found.stream().distinct().toList();
    }

    String toMarkdown() {
        StringBuilder text = new StringBuilder("# ").append(root.getAttribute("package")).append("\n\n");
        text.append("- **Version:** ").append(attribute(root, "versionName")).append(" (").append(attribute(root, "versionCode")).append(")\n");
        for (Element sdk : children(root, "uses-sdk")) {
            text.append("- **Android version:** needs API level ").append(attribute(sdk, "minSdkVersion")).append(", made for ").append(attribute(sdk, "targetSdkVersion")).append('\n');
        }
        launchers().forEach(name -> text.append("- **Starts in:** `").append(name).append("`\n"));
        List<String> permissions = permissions();
        if (!permissions.isEmpty()) {
            text.append("\n## What it may do\n");
            for (String permission : permissions) {
                String simple = permission.substring(permission.lastIndexOf('.') + 1);
                text.append("- `").append(permission).append('`').append(NOTABLE.containsKey(simple) ? ": **" + NOTABLE.get(simple) + "**" : "").append('\n');
            }
        }
        StringBuilder settings = new StringBuilder();
        StringBuilder entries = new StringBuilder();
        for (Element application : children(root, "application")) {
            if (attribute(application, "debuggable").equals("true")) {
                settings.append("- It can be debugged by anyone with access to the device\n");
            }
            if (attribute(application, "usesCleartextTraffic").equals("true")) {
                settings.append("- It allows network connections without encryption\n");
            }
            if (attribute(application, "allowBackup").equals("true")) {
                settings.append("- Its data can be copied through backups\n");
            }
            for (Element component : children(application, "activity", "activity-alias", "service", "receiver", "provider")) {
                String exported = attribute(component, "exported");
                boolean reachable = exported.equals("true") || exported.isEmpty() && !children(component, "intent-filter").isEmpty();
                if (reachable) {
                    String guard = attribute(component, "permission");
                    entries.append("- ").append(component.getTagName()).append(" `").append(fullName(attribute(component, "name"))).append('`').append(guard.isEmpty() ? "" : ", protected by `" + guard + "`").append('\n');
                }
            }
        }
        if (!settings.isEmpty()) {
            text.append("\n## Settings worth knowing\n").append(settings);
        }
        if (!entries.isEmpty()) {
            text.append("\n## What other apps can reach\n").append(entries);
        }
        return text.toString();
    }
}
