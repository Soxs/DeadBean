package dev.deadbean.ui;

import java.awt.Color;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.Image;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;

import javax.swing.ImageIcon;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;

import com.formdev.flatlaf.FlatLaf;
import com.formdev.flatlaf.fonts.jetbrains_mono.FlatJetBrainsMonoFont;
import dev.deadbean.Settings;
import org.fife.ui.rsyntaxtextarea.Style;
import org.fife.ui.rsyntaxtextarea.SyntaxScheme;
import org.fife.ui.rsyntaxtextarea.Token;

/** Colours, fonts and artwork. */
final class Themes {
    static final int SMALLEST_CODE = 8;
    static final int LARGEST_CODE = 40;

    private static int codeSize = 13;

    private Themes() {
    }

    static void install(Settings settings) {
        FlatJetBrainsMonoFont.install();
        codeSize = Math.clamp(settings.get("ui.codeSize", 13), SMALLEST_CODE, LARGEST_CODE);
        apply(settings.get("ui.theme", "dark"));
    }

    /** Switches every open window. */
    static void apply(String name) {
        FlatLaf.setup(name.equals("light") ? new DeadBeanLight() : new DeadBeanDark());
        for (Window window : Window.getWindows()) {
            SwingUtilities.updateComponentTreeUI(window);
        }
    }

    static boolean isDark() {
        return FlatLaf.isLafDark();
    }

    /** A colour from the theme, such as {@code syntax.keyword}. */
    static Color color(String key) {
        Color color = UIManager.getColor("DeadBean." + key);
        return color != null ? color : UIManager.getColor("Label.foreground");
    }

    static void setCodeSize(int size) {
        codeSize = Math.clamp(size, SMALLEST_CODE, LARGEST_CODE);
    }

    static int codeSize() {
        return codeSize;
    }

    static Font code() {
        return new Font(FlatJetBrainsMonoFont.FAMILY, Font.PLAIN, codeSize);
    }

    /** The interface font, larger or smaller by some points. */
    static Font text(int difference, boolean bold) {
        Font font = UIManager.getFont("Label.font");
        return font.deriveFont(bold ? Font.BOLD : Font.PLAIN, font.getSize2D() + difference);
    }

    static SyntaxScheme scheme() {
        SyntaxScheme scheme = new SyntaxScheme(true);
        Font plain = code();
        Font italic = plain.deriveFont(Font.ITALIC);
        Font bold = plain.deriveFont(Font.BOLD);
        for (int i = 0; i < scheme.getStyleCount(); i++) {
            Style style = scheme.getStyle(i);
            if (style != null) {
                style.foreground = color("syntax.text");
                style.background = null;
                style.font = plain;
                style.underline = false;
            }
        }
        style(scheme, "syntax.keyword", bold, Token.RESERVED_WORD, Token.RESERVED_WORD_2);
        style(scheme, "syntax.keyword", plain, Token.LITERAL_BOOLEAN);
        style(scheme, "syntax.string", plain, Token.LITERAL_CHAR, Token.LITERAL_STRING_DOUBLE_QUOTE, Token.LITERAL_BACKQUOTE);
        style(scheme, "syntax.number", plain, Token.LITERAL_NUMBER_DECIMAL_INT, Token.LITERAL_NUMBER_FLOAT, Token.LITERAL_NUMBER_HEXADECIMAL);
        style(scheme, "syntax.comment", italic, Token.COMMENT_EOL, Token.COMMENT_MULTILINE, Token.COMMENT_DOCUMENTATION, Token.COMMENT_KEYWORD, Token.COMMENT_MARKUP);
        style(scheme, "syntax.annotation", plain, Token.ANNOTATION);
        style(scheme, "syntax.type", plain, Token.DATA_TYPE);
        style(scheme, "syntax.method", plain, Token.FUNCTION);
        style(scheme, "syntax.field", plain, Token.VARIABLE);
        style(scheme, "syntax.label", plain, Token.PREPROCESSOR);
        style(scheme, "syntax.operator", plain, Token.OPERATOR, Token.SEPARATOR);
        style(scheme, "syntax.keyword", plain, Token.MARKUP_TAG_NAME);
        style(scheme, "syntax.type", plain, Token.MARKUP_TAG_ATTRIBUTE);
        style(scheme, "syntax.string", plain, Token.MARKUP_TAG_ATTRIBUTE_VALUE);
        style(scheme, "syntax.operator", plain, Token.MARKUP_TAG_DELIMITER);
        return scheme;
    }

    private static void style(SyntaxScheme scheme, String color, Font font, int... tokens) {
        for (int token : tokens) {
            Style style = scheme.getStyle(token);
            if (style != null) {
                style.foreground = color(color);
                style.font = font;
            }
        }
    }

    // ---- artwork

    static Image image(String name) {
        return new ImageIcon(Themes.class.getResource("art/" + name + ".png")).getImage();
    }

    /** Window icons in all sizes the system may want. */
    static List<Image> windowIcons() {
        List<Image> icons = new ArrayList<>();
        if (!GraphicsEnvironment.isHeadless()) {
            for (int size : new int[] {16, 20, 24, 32, 40, 48, 64, 128, 256}) {
                icons.add(image("logo-" + size));
            }
        }
        return icons;
    }

    static Image lockup() {
        return image(isDark() ? "lockup-dark" : "lockup-light");
    }
}
