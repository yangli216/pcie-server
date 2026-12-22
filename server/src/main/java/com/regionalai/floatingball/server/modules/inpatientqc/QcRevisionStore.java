package com.regionalai.floatingball.server.modules.inpatientqc;

import com.regionalai.floatingball.server.common.exception.ConflictException;
import lombok.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

interface QcRevisionStore {
    @Value
    class Revision {
        int revision;
        String itemId;
        String how;
        String supplement;
        String editor;
        String editedAt;
    }

    List<Revision> history(QcAccess.Scope scope);
    void append(QcAccess.Scope scope, Revision change);

    static ConflictException conflict() {
        return new ConflictException("IPQC_REVISION", "评分标准已更新，请刷新后重新核对");
    }
}

@Repository
class JdbcQcRevisionStore implements QcRevisionStore {
    private final JdbcTemplate db;

    JdbcQcRevisionStore(JdbcTemplate db) {
        this.db = db;
    }

    @Override
    public List<Revision> history(QcAccess.Scope scope) {
        return db.query("SELECT revision,item_id,check_text,supplement,editor_id,edited_at FROM c_ai_ipqc_revision "
            + "WHERE tenant_id=? AND org_id=? AND edition=? ORDER BY revision DESC",
            (rs, index) -> new Revision(rs.getInt(1), rs.getString(2), rs.getString(3),
                rs.getString(4) == null ? "" : rs.getString(4), rs.getString(5), rs.getTimestamp(6).toString()),
            scope.getTenant(), scope.getOrg(), QcStandard.EDITION);
    }

    @Override
    public void append(QcAccess.Scope scope, Revision change) {
        try {
            db.update("INSERT INTO c_ai_ipqc_revision "
                + "(tenant_id,org_id,edition,revision,item_id,check_text,supplement,editor_id) VALUES (?,?,?,?,?,?,?,?)",
                scope.getTenant(), scope.getOrg(), QcStandard.EDITION, change.getRevision(), change.getItemId(),
                change.getHow(), change.getSupplement(), scope.getUser());
        } catch (DuplicateKeyException race) {
            throw QcRevisionStore.conflict();
        }
    }
}
