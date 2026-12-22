package dev.acip.cv;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;

import dev.acip.cv.render.CvDocxRenderer;
import dev.acip.cv.render.CvLines;
import dev.acip.cv.render.CvPdfRenderer;
import dev.acip.cv.render.LetterLines;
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
public class CvRenderTests {

	public static final String CV = """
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
	void availabilityFollowsTheContractOfTheOffer() {
		String base = "{\"title\":\"Data engineer\",\"contractType\":%s,\"alternance\":{\"startDate\":\"2027-09\"}}";
		assertThat(contactLines(base.formatted("\"CDI\""))).containsExactly("Disponible à partir de 09/2027");
		assertThat(contactLines(base.formatted("null"))).containsExactly("Disponible à partir de 09/2027");
		assertThat(contactLines(base.formatted("\"STAGE\""))).containsExactly("Stage : Disponible à partir de 09/2027");
	}

	private List<String> contactLines(String cv) {
		return CvLines.of(this.json.readTree(cv)).stream().filter(l -> l.kind() == CvLines.Kind.CONTACT)
			.map(CvLines.Line::text).toList();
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

	@Test
	void aLongCvIsFittedOnOnePageByRemovingTheLeastUsefulItemsOnly() throws IOException {
		var cv = (tools.jackson.databind.node.ObjectNode) cv();
		var experiences = cv.withArray("experiences");
		var projects = cv.withArray("projects");
		var education = cv.withArray("education");
		for (int i = 0; i < 4; i++) {
			var exp = experiences.addObject().put("id", "x" + i).put("company", "Entreprise " + i).put("title", "Poste " + i);
			for (int b = 0; b < 5; b++) {
				exp.withArray("bullets").add("Réalisation détaillée numéro " + b + " avec suffisamment de texte pour occuper une ligne entière du document.");
			}
			projects.addObject().put("id", "p" + i).put("name", "Projet " + i).withArray("bullets").add("Description du projet " + i);
			education.addObject().put("degree", "Diplôme " + i).put("school", "École " + i);
		}
		var renderer = new CvPdfRenderer();
		var fitted = new dev.acip.cv.render.CvFit(renderer).fit(cv, null);
		try (PDDocument doc = Loader.loadPDF(renderer.render(fitted, null, "CV"))) {
			assertThat(doc.getNumberOfPages()).isEqualTo(1);
		}
		assertThat(fitted.path("fitted").size()).as("chaque retrait est noté").isPositive();
		assertThat(fitted.path("experiences").size()).as("aucune expérience n'est retirée").isEqualTo(5);
		fitted.path("experiences").forEach(e -> assertThat(e.path("bullets").size()).isGreaterThanOrEqualTo(2));
		assertThat(fitted.path("header").path("lastName").asString()).isEqualTo("Démo");
	}
	public static final String LETTER = """
			{"header":{"firstName":"Alex","lastName":"Démo","email":"alex@example.org","phone":"06 00 00 00 00",
			  "address":"1 rue de l'Exemple","city":"Paris","postalCode":"75011"},
			 "recipient":{"company":"Exemple SA","location":"Paris"},"date":"2026-12-18",
			 "subject":"Candidature en alternance : Administrateur systèmes","salutation":"Madame, Monsieur,",
			 "paragraphs":["Je souhaite rejoindre Exemple SA — votre équipe infrastructure.","J'administre des serveurs Linux."],
			 "closing":"Je vous prie d'agréer, Madame, Monsieur, l'expression de mes salutations distinguées.",
			 "signature":"Alex Démo"}""";

	@Test
	void letterRendersInPdfAndDocxWithoutLongDashes() throws IOException {
		var lines = LetterLines.of(this.json.readTree(LETTER));
		byte[] pdf = new CvPdfRenderer().render(lines, null, "Lettre de motivation Alex Démo");
		String text;
		try (PDDocument doc = Loader.loadPDF(pdf)) {
			assertThat(doc.getNumberOfPages()).isEqualTo(1);
			text = new PDFTextStripper().getText(doc);
		}
		assertThat(text).contains("Alex Démo", "Exemple SA", "Paris, le 18 décembre 2026",
				"Objet : Candidature en alternance : Administrateur systèmes", "Madame, Monsieur,",
				"Exemple SA, votre équipe infrastructure", "salutations distinguées");
		assertThat(text.indexOf("Objet")).isLessThan(text.indexOf("Madame, Monsieur,"));
		assertThat(text).doesNotContain("—").doesNotContain("–");
		byte[] docx = new CvDocxRenderer().render(lines, null, false, "Lettre");
		try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(docx));
				XWPFWordExtractor extractor = new XWPFWordExtractor(doc)) {
			assertThat(extractor.getText()).contains("Objet : Candidature", "J'administre des serveurs Linux.");
			assertThat(doc.getTables()).isEmpty();
		}
	}
}
