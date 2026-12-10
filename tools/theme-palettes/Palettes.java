import com.google.android.material.color.utilities.DynamicColor;
import com.google.android.material.color.utilities.DynamicScheme;
import com.google.android.material.color.utilities.Hct;
import com.google.android.material.color.utilities.MaterialDynamicColors;
import com.google.android.material.color.utilities.SchemeContent;
import com.google.android.material.color.utilities.SchemeMonochrome;
import com.google.android.material.color.utilities.SchemeNeutral;
import com.google.android.material.color.utilities.SchemeTonalSpot;

import java.io.File;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Builds the color resources and theme overlays for the themes in AppTheme.kt, using the same
 * Material color code that turns a wallpaper into colors. Run it through generate.sh.
 */
public class Palettes {

    record Palette(String id, String styleName, int seed, String scheme) {}

    // Each id must match an AppTheme entry. The scheme decides how closely the colors follow the
    // seed: tonal is the usual Material You look, content keeps the seed's strength, neutral is
    // almost grey, and mono is pure black and white.
    static final List<Palette> PALETTES = List.of(
        new Palette("paper", "Paper", 0xFFA08C74, "neutral"),
        new Palette("ink", "Ink", 0xFF808080, "mono"),
        new Palette("sage", "Sage", 0xFF86A37E, "tonal"),
        new Palette("sky", "Sky", 0xFF6F95C2, "tonal"),
        new Palette("lavender", "Lavender", 0xFF9A8AD6, "tonal"),
        new Palette("blush", "Blush", 0xFFD9919F, "tonal"),
        new Palette("clay", "Clay", 0xFFE8A27C, "content")
    );

    static DynamicScheme scheme(Palette palette, boolean dark) {
        Hct seed = Hct.fromInt(palette.seed);
        return switch (palette.scheme) {
            case "tonal" -> new SchemeTonalSpot(seed, dark, 0.0);
            case "content" -> new SchemeContent(seed, dark, 0.0);
            case "neutral" -> new SchemeNeutral(seed, dark, 0.0);
            case "mono" -> new SchemeMonochrome(seed, dark, 0.0);
            default -> throw new IllegalArgumentException(palette.scheme);
        };
    }

    /** Color role name, theme attribute, and how to compute it. */
    static Map<String, Map.Entry<String, Function<MaterialDynamicColors, DynamicColor>>> roles() {
        Map<String, Map.Entry<String, Function<MaterialDynamicColors, DynamicColor>>> r = new LinkedHashMap<>();
        r.put("primary", Map.entry("colorPrimary", MaterialDynamicColors::primary));
        r.put("onPrimary", Map.entry("colorOnPrimary", MaterialDynamicColors::onPrimary));
        r.put("primaryContainer", Map.entry("colorPrimaryContainer", MaterialDynamicColors::primaryContainer));
        r.put("onPrimaryContainer", Map.entry("colorOnPrimaryContainer", MaterialDynamicColors::onPrimaryContainer));
        r.put("secondary", Map.entry("colorSecondary", MaterialDynamicColors::secondary));
        r.put("onSecondary", Map.entry("colorOnSecondary", MaterialDynamicColors::onSecondary));
        r.put("secondaryContainer", Map.entry("colorSecondaryContainer", MaterialDynamicColors::secondaryContainer));
        r.put("onSecondaryContainer", Map.entry("colorOnSecondaryContainer", MaterialDynamicColors::onSecondaryContainer));
        r.put("tertiary", Map.entry("colorTertiary", MaterialDynamicColors::tertiary));
        r.put("onTertiary", Map.entry("colorOnTertiary", MaterialDynamicColors::onTertiary));
        r.put("tertiaryContainer", Map.entry("colorTertiaryContainer", MaterialDynamicColors::tertiaryContainer));
        r.put("onTertiaryContainer", Map.entry("colorOnTertiaryContainer", MaterialDynamicColors::onTertiaryContainer));
        r.put("error", Map.entry("colorError", MaterialDynamicColors::error));
        r.put("onError", Map.entry("colorOnError", MaterialDynamicColors::onError));
        r.put("errorContainer", Map.entry("colorErrorContainer", MaterialDynamicColors::errorContainer));
        r.put("onErrorContainer", Map.entry("colorOnErrorContainer", MaterialDynamicColors::onErrorContainer));
        r.put("background", Map.entry("android:colorBackground", MaterialDynamicColors::background));
        r.put("onBackground", Map.entry("colorOnBackground", MaterialDynamicColors::onBackground));
        r.put("surface", Map.entry("colorSurface", MaterialDynamicColors::surface));
        r.put("onSurface", Map.entry("colorOnSurface", MaterialDynamicColors::onSurface));
        r.put("surfaceVariant", Map.entry("colorSurfaceVariant", MaterialDynamicColors::surfaceVariant));
        r.put("onSurfaceVariant", Map.entry("colorOnSurfaceVariant", MaterialDynamicColors::onSurfaceVariant));
        r.put("outline", Map.entry("colorOutline", MaterialDynamicColors::outline));
        r.put("outlineVariant", Map.entry("colorOutlineVariant", MaterialDynamicColors::outlineVariant));
        r.put("inverseSurface", Map.entry("colorSurfaceInverse", MaterialDynamicColors::inverseSurface));
        r.put("inverseOnSurface", Map.entry("colorOnSurfaceInverse", MaterialDynamicColors::inverseOnSurface));
        r.put("inversePrimary", Map.entry("colorPrimaryInverse", MaterialDynamicColors::inversePrimary));
        r.put("primaryFixed", Map.entry("colorPrimaryFixed", MaterialDynamicColors::primaryFixed));
        r.put("onPrimaryFixed", Map.entry("colorOnPrimaryFixed", MaterialDynamicColors::onPrimaryFixed));
        r.put("primaryFixedDim", Map.entry("colorPrimaryFixedDim", MaterialDynamicColors::primaryFixedDim));
        r.put("onPrimaryFixedVariant", Map.entry("colorOnPrimaryFixedVariant", MaterialDynamicColors::onPrimaryFixedVariant));
        r.put("secondaryFixed", Map.entry("colorSecondaryFixed", MaterialDynamicColors::secondaryFixed));
        r.put("onSecondaryFixed", Map.entry("colorOnSecondaryFixed", MaterialDynamicColors::onSecondaryFixed));
        r.put("secondaryFixedDim", Map.entry("colorSecondaryFixedDim", MaterialDynamicColors::secondaryFixedDim));
        r.put("onSecondaryFixedVariant", Map.entry("colorOnSecondaryFixedVariant", MaterialDynamicColors::onSecondaryFixedVariant));
        r.put("tertiaryFixed", Map.entry("colorTertiaryFixed", MaterialDynamicColors::tertiaryFixed));
        r.put("onTertiaryFixed", Map.entry("colorOnTertiaryFixed", MaterialDynamicColors::onTertiaryFixed));
        r.put("tertiaryFixedDim", Map.entry("colorTertiaryFixedDim", MaterialDynamicColors::tertiaryFixedDim));
        r.put("onTertiaryFixedVariant", Map.entry("colorOnTertiaryFixedVariant", MaterialDynamicColors::onTertiaryFixedVariant));
        r.put("surfaceDim", Map.entry("colorSurfaceDim", MaterialDynamicColors::surfaceDim));
        r.put("surfaceBright", Map.entry("colorSurfaceBright", MaterialDynamicColors::surfaceBright));
        r.put("surfaceContainerLowest", Map.entry("colorSurfaceContainerLowest", MaterialDynamicColors::surfaceContainerLowest));
        r.put("surfaceContainerLow", Map.entry("colorSurfaceContainerLow", MaterialDynamicColors::surfaceContainerLow));
        r.put("surfaceContainer", Map.entry("colorSurfaceContainer", MaterialDynamicColors::surfaceContainer));
        r.put("surfaceContainerHigh", Map.entry("colorSurfaceContainerHigh", MaterialDynamicColors::surfaceContainerHigh));
        r.put("surfaceContainerHighest", Map.entry("colorSurfaceContainerHighest", MaterialDynamicColors::surfaceContainerHighest));
        return r;
    }

    static final String HEADER = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
        + "<!-- Made by tools/theme-palettes/generate.sh. Change the seeds there, not these values. -->\n"
        + "<resources>\n";

    public static void main(String[] args) throws Exception {
        File res = new File(args[0]);
        MaterialDynamicColors colors = new MaterialDynamicColors();
        var roles = roles();

        for (boolean dark : new boolean[] {false, true}) {
            StringBuilder xml = new StringBuilder(HEADER);
            for (int i = 0; i < PALETTES.size(); i++) {
                Palette palette = PALETTES.get(i);
                DynamicScheme scheme = scheme(palette, dark);
                if (i > 0) xml.append('\n');
                for (var role : roles.entrySet()) {
                    int argb = role.getValue().getValue().apply(colors).getArgb(scheme);
                    xml.append(String.format("    <color name=\"theme_%s_%s\">#%06X</color>\n",
                        palette.id, role.getKey(), argb & 0xFFFFFF));
                }
            }
            xml.append("</resources>\n");
            write(new File(res, dark ? "values-night" : "values"), "theme_palette_colors.xml", xml);
        }

        StringBuilder xml = new StringBuilder(HEADER);
        for (int i = 0; i < PALETTES.size(); i++) {
            Palette palette = PALETTES.get(i);
            if (i > 0) xml.append('\n');
            xml.append(String.format("    <style name=\"ThemeOverlay.Curbox.%s\" parent=\"\">\n", palette.styleName));
            for (var role : roles.entrySet()) {
                xml.append(String.format("        <item name=\"%s\">@color/theme_%s_%s</item>\n",
                    role.getValue().getKey(), palette.id, role.getKey()));
            }
            xml.append("    </style>\n");
        }
        xml.append("</resources>\n");
        write(new File(res, "values"), "theme_palettes.xml", xml);
    }

    static void write(File dir, String name, CharSequence text) throws Exception {
        dir.mkdirs();
        Files.writeString(new File(dir, name).toPath(), text);
    }
}
