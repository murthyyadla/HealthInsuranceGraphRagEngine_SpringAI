package com.myhealthinsure.adapter.neo4j;

import com.myhealthinsure.adapter.neo4j.Ontology.ClinicalKind;
import com.myhealthinsure.adapter.neo4j.Ontology.ClinicalNode;
import com.myhealthinsure.domain.model.ClinicalTerms;
import com.myhealthinsure.domain.port.QuestionTermMatcher;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Matches a question against the conditions and procedures the graph is seeded with
 * ({@link Ontology#mentionedIn}), and reads the plan years it names. Each matched node becomes its
 * display name, which {@link Ontology#COVERAGE_QUERY} finds by name. "MRI" becomes the MRIs the
 * question's body site or condition points to ({@link Ontology#proceduresMeant}). A procedure at a
 * body site the graph has no rules for ({@link Ontology#otherBodySite}) matches no terms.
 */
public final class OntologyTermMatcher implements QuestionTermMatcher {

    /**
     * A four-digit number on its own: not part of a longer number (CPT 73721), a dollar amount
     * ($2025) or a number with a thousands comma (2,025). Years listed without spaces ("2026,2027")
     * are each one.
     */
    private static final Pattern YEAR = Pattern.compile("(?<![$\\d])\\b(\\d{4})\\b(?!,\\d{3}\\b)");

    @Override
    public ClinicalTerms match(String question) {
        List<ClinicalNode> mentioned = Ontology.mentionedIn(question);
        if (mentioned.isEmpty()) {
            return ClinicalTerms.none();
        }
        String otherSite = Ontology.otherBodySite(question, mentioned);
        if (!otherSite.isEmpty()) {
            return ClinicalTerms.atOtherBodySite(otherSite, years(question));
        }
        return new ClinicalTerms(
                names(Ontology.conditionsMeant(question, mentioned)),
                names(Ontology.proceduresMeant(question, mentioned)),
                years(question));
    }

    @Override
    public List<String> conditionsCoded(Collection<String> icd10Codes, Collection<String> procedures) {
        Set<String> codes = icd10Codes.stream()
                .map(code -> code.strip().toUpperCase(Locale.ROOT))
                .collect(Collectors.toSet());
        return names(conditionsFor(procedures).stream().filter(n -> codes.contains(n.code())).toList());
    }

    @Override
    public List<String> knownConditions(Collection<String> procedures) {
        return names(conditionsFor(procedures));
    }

    @Override
    public List<String> proceduresFor(Collection<String> conditions, Collection<String> procedures) {
        return names(Ontology.proceduresIndicated(
                named(procedures, ClinicalKind.PROCEDURE), named(conditions, ClinicalKind.CONDITION)));
    }

    /** The conditions that are a reason for any of {@code procedures} (display names). */
    private static List<ClinicalNode> conditionsFor(Collection<String> procedures) {
        List<ClinicalNode> wanted = named(procedures, ClinicalKind.PROCEDURE);
        return Ontology.ofKind(ClinicalKind.CONDITION, Ontology.CLINICAL_NODES).stream()
                .filter(condition -> wanted.stream().anyMatch(procedure -> Ontology.indicates(condition, procedure)))
                .toList();
    }

    private static List<ClinicalNode> named(Collection<String> names, ClinicalKind kind) {
        return Ontology.ofKind(kind, Ontology.CLINICAL_NODES).stream()
                .filter(node -> names.contains(node.displayName()))
                .toList();
    }

    private static List<String> names(List<ClinicalNode> nodes) {
        return nodes.stream().map(ClinicalNode::displayName).toList();
    }

    /** The four-digit numbers in {@code question}; {@link ClinicalTerms} keeps the plausible years. */
    static List<Integer> years(String question) {
        Matcher matcher = YEAR.matcher(question == null ? "" : question);
        Stream.Builder<Integer> years = Stream.builder();
        while (matcher.find()) {
            years.add(Integer.parseInt(matcher.group(1)));
        }
        return years.build().toList();
    }
}
