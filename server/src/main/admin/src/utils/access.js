export const ORG_ANALYST = 'ORG_ANALYST'
export const ORG_ADMIN = 'ORG_ADMIN'
export const SYSTEM_ADMIN = 'SYSTEM_ADMIN'
export const EMR_QC_REVIEWER = 'EMR_QC_REVIEWER'
export const INPATIENT_QC_REVIEWER = 'INPATIENT_QC_REVIEWER'

export function userRoles(user) {
  return user && Array.isArray(user.roles) ? user.roles : []
}

function isBbpAdmin(user) {
  const roles = userRoles(user)
  return Boolean(user && user.authProvider === 'BBP' && (roles.includes(SYSTEM_ADMIN) || roles.includes(ORG_ADMIN)))
}

function canUseQc(user, reviewerRole) {
  return Boolean(user && user.authProvider === 'BBP' && user.bbpOrgId &&
    (isBbpAdmin(user) || userRoles(user).includes(reviewerRole)))
}

export function canUseInpatientQc(user) {
  return canUseQc(user, INPATIENT_QC_REVIEWER)
}

export function canUseOutpatientQc(user) {
  return canUseQc(user, EMR_QC_REVIEWER)
}

function isRestrictedBbpUser(user) {
  return Boolean(user && user.authProvider === 'BBP' && !isBbpAdmin(user) &&
    userRoles(user).some(role => role === ORG_ANALYST || role === EMR_QC_REVIEWER || role === INPATIENT_QC_REVIEWER))
}

export function defaultAdminLandingPath(user) {
  if (!isRestrictedBbpUser(user)) return '/overview'
  const roles = userRoles(user)
  if (roles.includes(ORG_ANALYST)) return '/analytics'
  return roles.includes(EMR_QC_REVIEWER) ? '/emr-qc' : '/inpatient-qc'
}

function routeHasMeta(route, key) {
  return Boolean(route && Array.isArray(route.matched) &&
    route.matched.some(record => record.meta && record.meta[key]))
}

export function resolveAdminRouteRedirect(route, user) {
  const fallback = defaultAdminLandingPath(user)
  if (routeHasMeta(route, 'bbpOnly') && (!user || user.authProvider !== 'BBP')) return fallback
  if (routeHasMeta(route, 'inpatientQc')) return canUseInpatientQc(user) ? '' : fallback
  if (routeHasMeta(route, 'outpatientQc')) return canUseOutpatientQc(user) ? '' : fallback
  if (isRestrictedBbpUser(user) &&
    !(routeHasMeta(route, 'organizationStatistics') && userRoles(user).includes(ORG_ANALYST))) {
    return fallback
  }
  return ''
}

export function isBbpOrganizationScopedUser(user) {
  return Boolean(user && user.authProvider === 'BBP' && !userRoles(user).includes(SYSTEM_ADMIN))
}

export function bbpOrganizationOption(user) {
  if (!user || !user.bbpOrgId) return null
  const id = String(user.bbpOrgId)
  const name = user.bbpOrgName || user.bbpOrgCode || id
  return {
    id,
    label: name === id ? id : `${name}（${id}）`
  }
}
