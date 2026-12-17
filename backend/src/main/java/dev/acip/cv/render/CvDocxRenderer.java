package dev.acip.cv.render;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Locale;

import dev.acip.cv.render.CvLines.Line;
import org.apache.poi.common.usermodel.PictureType;
import org.apache.poi.util.Units;
import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.Borders;
import tools.jackson.databind.JsonNode;

import org.springframework.stereotype.Component;

/**
 * CV en DOCX modifiable : mêmes lignes que le PDF, tout dans le corps du document (rien dans l'en-tête ni le pied de
 * page, que beaucoup d'ATS ignorent), sans tableau ; la photo est une image en ligne, en haut, facultative.
 */
@Component
public class CvDocxRenderer {

	private static final String FONT = "Calibri";

	public byte[] render(JsonNode cv, byte[] photo, boolean photoIsPng, String title) {
		return render(CvLines.of(cv), photo, photoIsPng, title);
	}

	/** Rend des lignes déjà construites : le CV ({@link CvLines}) ou la lettre ({@link LetterLines}). */
	public byte[] render(java.util.List<Line> lines, byte[] photo, boolean photoIsPng, String title) {
		try (XWPFDocument doc = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
			doc.getProperties().getCoreProperties().setTitle(title);
			doc.getProperties().getCoreProperties().setCreator("ACIP");
			if (photo != null) {
				XWPFParagraph p = doc.createParagraph();
				p.setAlignment(ParagraphAlignment.RIGHT);
				var image = javax.imageio.ImageIO.read(new ByteArrayInputStream(photo));
				int height = 96;
				int width = image == null ? 76 : Math.round(height * (float) image.getWidth() / image.getHeight());
				p.createRun().addPicture(new ByteArrayInputStream(photo), photoIsPng ? PictureType.PNG : PictureType.JPEG,
						"photo", Units.toEMU(width), Units.toEMU(height));
			}
			for (Line line : lines) {
				XWPFParagraph p = doc.createParagraph();
				p.setSpacingAfter(40);
				switch (line.kind()) {
					case NAME -> run(p, line.text(), 20, true, false);
					case TITLE -> run(p, line.text(), 13, true, false);
					case CONTACT -> run(p, line.text(), 9, false, false);
					case SECTION -> {
						p.setSpacingBefore(200);
						p.setBorderBottom(Borders.SINGLE);
						run(p, line.text().toUpperCase(Locale.ROOT), 11, true, false);
					}
					case ITEM_TITLE -> {
						p.setSpacingBefore(100);
						run(p, line.text(), 10.5, true, false);
					}
					case ITEM_META -> run(p, line.text(), 9, false, true);
					case BULLET -> {
						p.setIndentationLeft(280);
						p.setIndentationHanging(200);
						run(p, "•\t" + line.text(), 10, false, false);
					}
					case TEXT -> run(p, line.text(), 10, false, false);
					case PARAGRAPH -> {
						p.setSpacingBefore(160);
						run(p, line.text(), 11, false, false);
					}
				}
			}
			doc.write(out);
			return out.toByteArray();
		}
		catch (IOException | org.apache.poi.openxml4j.exceptions.InvalidFormatException ex) {
			throw new UncheckedIOException("Rendu DOCX impossible", ex instanceof IOException io ? io : new IOException(ex));
		}
	}

	private static void run(XWPFParagraph p, String text, double size, boolean bold, boolean italic) {
		XWPFRun run = p.createRun();
		run.setFontFamily(FONT);
		run.setFontSize(size);
		run.setBold(bold);
		run.setItalic(italic);
		run.setText(text);
	}
}
