// Fragmentul nu ajunge la server. Il eliminam devreme din URL si il pastram numai in memorie.
let pending = null;
export function captureIdentityLink() {
  const path = location.pathname.replace(/\/$/, '');
  if (!['/confirma-email', '/reseteaza-parola'].includes(path) || !location.hash) return false;
  const match = /^#token=([A-Za-z0-9_-]{43})$/.exec(location.hash);
  pending = match ? { path, token: match[1] } : null;
  history.replaceState(history.state, '', location.pathname + location.search);
  return true;
}
export function takeIdentityToken() {
  captureIdentityLink();
  const link = pending;
  pending = null;
  return link?.path === location.pathname.replace(/\/$/, '') ? link.token : null;
}
captureIdentityLink();
