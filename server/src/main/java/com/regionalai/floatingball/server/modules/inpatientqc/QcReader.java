package com.regionalai.floatingball.server.modules.inpatientqc;

import lombok.Value;

import java.util.List;

/** One request per target document, with all applicable clauses in the same revision. */
interface QcReader {
    @Value
    class Request {
        QcAccess.Scope scope;
        QcStandard.Sheet sheet;
        List<QcStandard.Item> items;
        QcSource.Admission admission;
        QcSource.Document target;

        String prompt() {
            return sheet.prompt(items);
        }
    }

    List<QcScoring.Check> read(Request request);
}
