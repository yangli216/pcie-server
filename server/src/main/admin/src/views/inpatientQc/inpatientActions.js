// The server decides eligibility and whether previous results can be reused.
export function stayAction(row) {
  if (row?.canResume) return { list: '继续质控', detail: '继续质控', title: '质控剩余文书' }
  if (row?.reviewed) return { list: '重新质控', detail: '全部重评', title: '重新质控整份病历' }
  return { list: '开始质控', detail: '全部质控', title: '质控整份病历' }
}

export function taskConfirmation(count, { row, retry } = {}) {
  const reset = '原结果将被替换，之前的忽略和否决决定将撤销。操作记录保留。'
  if (!row) {
    const title = retry ? '重试未完成的质控' : '批量质控'
    const scope = retry ? '将重试 ' + count + ' 次住院的质控任务。' : '已选 ' + count + ' 次住院，含可评草稿。'
    return {
      title, confirmButtonText: retry ? '开始重试' : '批量质控',
      message: scope + '病历和评分标准未变且有未评文书时，只补评剩余文书。其余按整份病历质控。整份重评时，' + reset
    }
  }
  const { title, detail } = stayAction(row)
  const scope = '本次住院的可评文书' + (row.draftCount ? '（含 ' + row.draftCount + ' 份草稿）' : '')
  if (row.canResume) {
    return {
      title, confirmButtonText: detail,
      message: '已质控 ' + row.reviewed + ' 份，只补评剩余文书。若病历或评分标准有变，将重新质控整份病历，' + reset
    }
  }
  if (row.reviewed) {
    return {
      title, confirmButtonText: '重新质控',
      message: (row.outdated ? '评分标准已更新。' : '') + '将重新检查' + scope + '。' + reset
    }
  }
  return { title, confirmButtonText: '开始质控', message: '将按当前评分标准检查' + scope + '。' }
}

export function reviewPrompt(issue, action) {
  const veto = action === 'confirm'
  const effect = veto ? '确认后将计入本次住院的扣分，多项否决只扣一次。' : '忽略后，此问题不计入问题数和扣分。'
  const scope = issue.evidence?.length > 1 ? '此操作对该问题的全部依据生效。' : ''
  return {
    title: veto ? '确认否决项' : '忽略此问题',
    confirmButtonText: veto ? '确认否决' : '确认忽略',
    message: effect + scope + '请填写复核原因（1–200 字），避免填写患者身份信息。'
  }
}

export function undoReviewLabel(issue) {
  return issue.confirmed || issue.decision?.action === 'confirm' ? '撤销否决' : '撤销忽略'
}
