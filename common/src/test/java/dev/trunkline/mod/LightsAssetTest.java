package dev.trunkline.mod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/** The lamps made by the scripts/gen_*.py art scripts: how fast they flash, and that no face of one shows an empty pixel. */
class LightsAssetTest {
    private static final Path ASSETS = Path.of("src/main/resources/assets/trunkline");
    private static final Path TEXTURES = ASSETS.resolve("textures/block/lights");

    private static JsonObject json(Path path) throws IOException {
        return JsonParser.parseString(Files.readString(path)).getAsJsonObject();
    }

    private static boolean bright(int argb) {
        return Math.max(argb >> 16 & 255, Math.max(argb >> 8 & 255, argb & 255)) > 150;
    }

    @Test
    void noLampFlashesMoreThanThreeTimesASecond() throws IOException {
        var tooFast = new ArrayList<String>();
        int animated = 0;
        try (var files = Files.list(TEXTURES)) {
            for (var meta : files.filter(f -> f.toString().endsWith(".mcmeta")).sorted().toList()) {
                animated++;
                var name = meta.getFileName().toString().replace(".mcmeta", "");
                var image = ImageIO.read(TEXTURES.resolve(name).toFile());
                int frames = image.getHeight() / 16;
                var animation = json(meta).getAsJsonObject("animation");
                int time = animation.has("frametime") ? animation.get("frametime").getAsInt() : 1;
                for (int u = 0; u < 16; u++) {
                    for (int v = 0; v < 16; v++) {
                        List<Integer> rises = new ArrayList<>();
                        // Long enough for every second to be seen, across the wrap too.
                        for (int frame = 1; frame <= 3 * Math.max(frames, 20); frame++) {
                            if (bright(image.getRGB(u, frame % frames * 16 + v))
                                    && !bright(image.getRGB(u, (frame - 1) % frames * 16 + v))) {
                                rises.add(frame * time);
                            }
                        }
                        for (int i = 3; i < rises.size(); i++) {
                            if (rises.get(i) - rises.get(i - 3) < 20) {
                                tooFast.add(name + " at " + u + "," + v);
                                break;
                            }
                        }
                    }
                }
            }
        }
        assertTrue(animated > 0);
        assertEquals(List.of(), tooFast);
    }

    @Test
    void everyFaceOfALampIsPainted() throws IOException {
        var empty = new ArrayList<String>();
        try (var files = Files.list(ASSETS.resolve("models/block/lights"))) {
            for (var file : files.sorted().toList()) {
                var model = json(file);
                var lamp = model.getAsJsonObject("textures").get("lamp").getAsString().replace("trunkline:block/", "");
                var image = ImageIO.read(ASSETS.resolve("textures/block/" + lamp + ".png").toFile());
                for (var element : model.getAsJsonArray("elements")) {
                    for (var face : element.getAsJsonObject().getAsJsonObject("faces").entrySet()) {
                        var value = face.getValue().getAsJsonObject();
                        if (!value.get("texture").getAsString().equals("#lamp")) continue;
                        var uv = value.getAsJsonArray("uv");
                        for (int frame = 0; frame < image.getHeight() / 16; frame++) {
                            for (int u = uv.get(0).getAsInt(); u < uv.get(2).getAsInt(); u++) {
                                for (int v = uv.get(1).getAsInt(); v < uv.get(3).getAsInt(); v++) {
                                    if (image.getRGB(u, frame * 16 + v) >>> 24 != 255) {
                                        empty.add(file.getFileName() + " " + u + "," + v);
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        assertEquals(List.of(), empty);
    }

    @Test
    void aLampOnAnOuterFaceIsCulledWithIt() throws IOException {
        // Else a device standing against a neighbour or a wall still meshes and draws the lamps on that side.
        var wrong = new ArrayList<String>();
        int culled = 0;
        try (var files = Files.list(ASSETS.resolve("models/block/lights"))) {
            for (var file : files.sorted().toList()) {
                for (var element : json(file).getAsJsonArray("elements")) {
                    var faces = element.getAsJsonObject().getAsJsonObject("faces");
                    // A box (the mast's arm and lamp) is not a lamp lying on a face.
                    if (faces.size() != 1) continue;
                    var face = faces.entrySet().iterator().next();
                    var from = element.getAsJsonObject().getAsJsonArray("from");
                    var side = face.getKey();
                    int axis = side.equals("west") || side.equals("east") ? 0
                            : side.equals("up") || side.equals("down") ? 1 : 2;
                    double outer = side.equals("north") || side.equals("west") || side.equals("down") ? 0 : 16;
                    boolean outside = Math.abs(from.get(axis).getAsDouble() - outer) < 0.5;
                    var cull = face.getValue().getAsJsonObject().get("cullface");
                    if (cull != null) culled++;
                    if (outside ? cull == null || !cull.getAsString().equals(side) : cull != null) {
                        wrong.add(file.getFileName() + " " + side + " " + from);
                    }
                }
            }
        }
        assertTrue(culled > 0 || !wrong.isEmpty());
        assertEquals(List.of(), wrong);
    }
}
