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
 * display name, which {@link Ontology#COVERAGE_QUERY} finds by name.
 */
public final class OntologyTermMatcher implements QuestionTermMatcher {

    /**
     * A four-digit number on its own: not part of a longer number (CPT 73721), a dollar amount
     * ($2025) or a thousands group (2,025).
     */
    private static final Pattern YEAR = Pattern.compile("(?<![$\\d,])\\b(\\d{4})\\b(?!,\\d)");

    @Override
    public ClinicalTerms match(String question) {
        List<ClinicalNode> mentioned = Ontology.mentionedIn(question);
        if (mentioned.isEmpty()) {
            return ClinicalTerms.none();
        }
        return new ClinicalTerms(
                names(mentioned, ClinicalKind.CONDITION), names(mentioned, ClinicalKind.PROCEDURE), years(question));
    }

    @Override
    public List<String> conditionsCoded(Collection<String> icd10Codes) {
        Set<String> codes = icd10Codes.stream()
                .map(code -> code.strip().toUpperCase(Locale.ROOT))
                .collect(Collectors.toSet());
        return Ontology.CLINICAL_NODES.stream()
                .filter(n -> n.kind() == ClinicalKind.CONDITION && codes.contains(n.code()))
                .map(ClinicalNode::displayName)
                .toList();
    }

    @Override
    public List<String> knownConditions() {
        return names(Ontology.CLINICAL_NODES, ClinicalKind.CONDITION);
    }

    private static List<String> names(List<ClinicalNode> nodes, ClinicalKind kind) {
        return nodes.stream().filter(n -> n.kind() == kind).map(ClinicalNode::displayName).toList();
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
