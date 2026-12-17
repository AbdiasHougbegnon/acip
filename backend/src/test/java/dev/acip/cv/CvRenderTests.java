package dev.acip.cv;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import dev.acip.cv.render.CvDocxRenderer;
import dev.acip.cv.render.CvPdfRenderer;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** Le PDF et le DOCX gardent un texte extractible, dans l'ordre, avec les sections standard lues par les ATS. */
class CvRenderTests {

	static final String CV = """
			{"header":{"firstName":"Alex","lastName":"Démo","email":"alex@example.org","phone":"06 00 00 00 00",
			  "city":"Paris","postalCode":"75011","github":"github.com/alex-demo"},
			 "title":"Administrateur systèmes et réseaux en alternance",
			 "summary":"Étudiant en cycle ingénieur ; j’administre des serveurs Linux et Windows ≥ 2 ans — sécurité.",
			 "alternance":{"rhythm":"3 semaines / 1 semaine","startDate":"2026-09","durationMonths":24},
			 "experiences":[{"id":"x1","company":"Démo SAS","title":"Développeur back-end","contractType":"STAGE",
			   "startDate":"2025-02","endDate":"2025-07","location":"Lyon",
			   "bullets":["Développement d'API REST en Java et Spring Boot","Mise en place d'une supervision des serveurs"]}],
			 "projects":[{"id":"p1","name":"Laboratoire réseau","bullets":["Maquette VLAN, DHCP et DNS sous GNS3"]}],
			 "education":[{"school":"École Démo","degree":"Cycle ingénieur","degreeLevel":"Bac+5","startDate":"2024-09","current":true}],
			 "certifications":[{"name":"Démo Cloud Fondamentaux","date":"2026-03"}],
			 "skills":[{"category":"Systèmes","items":["Linux","Windows Server","Active Directory"]}],
			 "languages":[{"name":"Anglais","level":"B2"}]}""";

	private final JsonMapper json = JsonMapper.builder().build();

	private JsonNode cv() {
		return this.json.readTree(CV);
	}

	@Test
	void pdfTextIsExtractableInReadingOrder() throws IOException {
		byte[] pdf = new CvPdfRenderer().render(cv(), null, "CV Alex Démo");
		String text;
		try (PDDocument doc = Loader.loadPDF(pdf)) {
			assertThat(doc.getNumberOfPages()).isEqualTo(1);
			assertThat(doc.getDocumentInformation().getTitle()).isEqualTo("CV Alex Démo");
			text = new PDFTextStripper().getText(doc);
		}
		assertThat(text).contains("Alex Démo", "alex@example.org", "Administrateur systèmes et réseaux en alternance",
				"Rythme : 3 semaines / 1 semaine", "EXPÉRIENCE PROFESSIONNELLE", "Développeur back-end | Démo SAS",
				"02/2025 à 07/2025", "FORMATION", "Cycle ingénieur (Bac+5) | École Démo", "Depuis 09/2024",
				"COMPÉTENCES", "Systèmes : Linux, Windows Server, Active Directory", "j’administre");
		assertThat(text.indexOf("PROFIL")).isLessThan(text.indexOf("EXPÉRIENCE")).isLessThan(text.indexOf("FORMATION"));
		assertThat(text).contains(">= 2 ans").as("un caractère hors police est remplacé, pas perdu");
		assertThat(text).doesNotContain("—").doesNotContain("–").as("aucun tiret long dans le CV");
		assertThat(text).contains("2 ans, sécurité").as("un tiret long écrit par un agent devient une virgule");
	}

	@Test
	void docxKeepsEverythingInTheBodyAndTheOptionalPhotoInline() throws IOException {
		byte[] photo = dev.acip.profile.UploadReaderTests.png(300, 380);
		byte[] docx = new CvDocxRenderer().render(cv(), photo, true, "CV Alex Démo");
		try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(docx));
				XWPFWordExtractor extractor = new XWPFWordExtractor(doc)) {
			assertThat(doc.getHeaderList()).isEmpty();
			assertThat(doc.getFooterList()).isEmpty();
			assertThat(doc.getTables()).isEmpty();
			assertThat(doc.getAllPictures()).hasSize(1);
			assertThat(extractor.getText()).contains("Alex Démo", "EXPÉRIENCE PROFESSIONNELLE",
					"Développement d'API REST en Java et Spring Boot", "Anglais (B2)");
		}
		byte[] withoutPhoto = new CvDocxRenderer().render(cv(), null, false, "CV");
		try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(withoutPhoto))) {
			assertThat(doc.getAllPictures()).isEmpty();
		}
	}

	@Test
	void pdfWithPhotoStillExtractsTheSameText() throws IOException {
		byte[] pdf = new CvPdfRenderer().render(cv(), dev.acip.profile.UploadReaderTests.png(300, 380), "CV");
		try (PDDocument doc = Loader.loadPDF(pdf)) {
			assertThat(new PDFTextStripper().getText(doc)).contains("Alex Démo", "Administrateur systèmes");
		}
	}
}
