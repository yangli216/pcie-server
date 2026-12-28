package com.regionalai.floatingball.server.modules.inpatientqc;

import com.regionalai.floatingball.server.common.exception.BusinessException;
import com.regionalai.floatingball.server.modules.inpatientqc.QcAccess.Scope;
import com.regionalai.floatingball.server.modules.inpatientqc.QcSource.Admission;
import lombok.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.annotation.PreDestroy;
import java.util.*;
import java.util.concurrent.*;

@Service
class QcTasks {
    private final QcSource source;
    private final QcStandard standard;
    private final QcWorkbench workbench;
    private final QcStore store;
    private final ExecutorService pool = new ThreadPoolExecutor(5, 5, 30, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(50), new ThreadPoolExecutor.AbortPolicy());

    QcTasks(QcSource source, QcStandard standard, QcWorkbench workbench, QcStore store) {
        this.source = source;
        this.standard = standard;
        this.workbench = workbench;
        this.store = store;
    }

    @Value
    static class Task {
        String taskId;
        List<String> admissionIds;
        int finished;
        int partialCount;
        Map<String, String> failed;
        String status;

        public int getTotal() {
            return admissionIds.size();
        }

        public boolean isRunning() {
            return "queued".equals(status) || "running".equals(status);
        }
    }

    Task start(Scope scope, List<String> ids) {
        if (ids == null || ids.isEmpty() || ids.size() > 50 || ids.stream().anyMatch(id -> !StringUtils.hasText(id))
            || new HashSet<>(ids).size() != ids.size()) throw new BusinessException("请选择 1 至 50 次不重复的住院");
        int count = 0;
        boolean hasTarget = false;
        for (String id : ids) {
            Admission admission = source.directory(scope, id);
            if (ids.size() > 1 && !"已出院".equals(admission.getStage())) throw new BusinessException("批量质控只支持已出院记录");
            hasTarget |= admission.canAnalyze();
            count += admission.getDocuments().size();
        }
        if (!hasTarget) throw new BusinessException("所选住院需另评或暂无可质控的文书，请刷新列表");
        if (count > 500) throw new BusinessException("单次任务不能超过 500 份文书");
        QcStandard.Sheet sheet = standard.get(scope);
        List<String> selected = Collections.unmodifiableList(new ArrayList<>(ids));
        Task task = new Task(UUID.randomUUID().toString(), selected, 0, 0, Collections.emptyMap(), "queued");
        store.createTask(scope, task, sheet.revision);
        try {
            pool.execute(() -> run(scope, selected, sheet, task.taskId));
        } catch (RejectedExecutionException busy) {
            store.interrupt(scope, task.taskId);
            throw new BusinessException("质控任务队列已满，请稍后重试");
        }
        return task;
    }

    private void run(Scope scope, List<String> ids, QcStandard.Sheet sheet, String taskId) {
        boolean complete = false;
        try {
            store.markRunning(scope, taskId);
            for (int i = 0; i < ids.size(); i++) {
                if (Thread.currentThread().isInterrupted()) return;
                Task task = get(scope, taskId);
                if (!task.isRunning() || task.finished != i) return;
                try {
                    workbench.analyze(scope, ids.get(i), null, sheet, task);
                } catch (RuntimeException failure) {
                    // A failed attempt advances the task only if its log was committed.
                    if (get(scope, taskId).finished != i + 1) return;
                }
            }
            complete = true;
        } finally {
            if (!complete) store.interrupt(scope, taskId);
        }
    }

    Task get(Scope scope, String taskId) {
        Task task = store.task(scope, taskId);
        if (task == null && !"latest".equals(taskId)) throw new BusinessException("未找到本人的任务");
        return task;
    }

    @PreDestroy
    void close() {
        pool.shutdownNow();
    }
}
