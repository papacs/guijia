import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;

// Decode the 384px PNG resized to the 256px desktop widget. Do not print pairing secrets.
class CheckQR {
    public static void main(String[] args) throws Exception {
        var source = ImageIO.read(System.in);
        var resized = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
        var g = resized.createGraphics();
        g.drawImage(source, 0, 0, 256, 256, null);
        g.dispose();
        var reader = new MultiFormatReader();
        var pixels = resized.getRGB(0, 0, 256, 256, null, 0, 256);
        var data = new RGBLuminanceSource(256, 256, pixels);
        String raw = reader.decode(new BinaryBitmap(new HybridBinarizer(data))).getText();
        if (!raw.contains("\"app\":\"guijia1\"") || !raw.contains("\"code\":") ||
            !raw.contains("\"pin\":") || !raw.contains("\"ip\":") || raw.contains("demo"))
            throw new IllegalArgumentException("Unexpected QR payload");
    }
}
