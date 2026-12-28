package com.regionalai.floatingball.server.modules.inpatientqc;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.regionalai.floatingball.server.common.api.PageResponse;
import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.modules.phisemr.service.PhisContentNormalizer;
import lombok.AllArgsConstructor;
import lombok.ToString;
import lombok.Value;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

interface QcSource {
    @Value
    @AllArgsConstructor
    class Document {
        String id;
        String type;
        String originalTitle;
        String time;
        String titleTime;
        String state;
        @JsonIgnore @ToString.Exclude String body;
        @JsonIgnore String sourceId;
        @JsonIgnore String version;

        Document(String id, String type, String time, String titleTime, String state, String body,
                 String sourceId, String version) {
            this(id, type, type, time, titleTime, state, body, sourceId, version);
        }

        Document(String id, String type, String time, String state, String body) {
            this(id, type, time, null, state, body, id,
                body == null ? null : PhisContentNormalizer.sha256(body));
        }

        Document metadata() {
            return body == null ? this : withBody(null);
        }

        Document withBody(String text) {
            return new Document(id, type, originalTitle, time, titleTime, state, text, sourceId, version);
        }

        boolean available() {
            return version != null;
        }

        boolean draft() {
            return "草稿".equals(state);
        }

        boolean eligible() {
            return available() && !draft() && !"佐证".equals(state) && !"未写".equals(state);
        }

        boolean readable() {
            return body != null;
        }
    }

    @Value
    class Admission {
        String admissionId;
        String inpatientNo;
        String name;
        String department;
        String doctor;
        String admitted;
        String discharged;
        String stage;
        boolean separate;
        @JsonIgnore @ToString.Exclude String patientId;
        @JsonIgnore @ToString.Exclude Map<String, String> clinicalContext;
        List<Document> documents;

        Admission withDocuments(List<Document> docs) {
            return withDocuments(docs, patientId, separate);
        }

        Admission withDocuments(List<Document> docs, String patient, boolean separate) {
            return new Admission(admissionId, inpatientNo, name, department, doctor, admitted, discharged, stage,
                separate, patient, clinicalContext, java.util.Collections.unmodifiableList(docs));
        }

        Admission metadata() {
            return withDocuments(documents.stream().map(Document::metadata).collect(Collectors.toList()));
        }

        boolean canAnalyze() {
            return !separate && documents.stream().anyMatch(Document::eligible);
        }

        Document document(String id) {
            return documents.stream().filter(d -> d.getId().equals(id)).findFirst()
                .orElseThrow(() -> new BusinessException("该次住院中未找到文书"));
        }
    }

    @Value
    class Search {
        LocalDate from;
        LocalDate to;
        String name;
        String inpatientNo;
        int current;
        int size;
    }

    PageResponse<Admission> page(QcAccess.Scope scope, Search search);

    default Admission withDirectory(QcAccess.Scope scope, Admission admission) {
        return admission.metadata();
    }

    Admission directory(QcAccess.Scope scope, String id);

    default Admission load(QcAccess.Scope scope, Admission directory) {
        return directory;
    }

    default String body(QcAccess.Scope scope, String id, String documentId) {
        Document doc = get(scope, id).document(documentId);
        if (!doc.readable()) throw new BusinessException("该文书未写，暂无正文");
        return doc.getBody();
    }

    default Admission get(QcAccess.Scope scope, String id) {
        return load(scope, directory(scope, id));
    }
}
