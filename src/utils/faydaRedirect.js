export function faydaAuthorizationUrl(authorizationUrl, frontendOrigin) {
  const authorization = new URL(authorizationUrl);
  const redirectUri = authorization.searchParams.get('redirect_uri');
  const callback = redirectUri ? new URL(redirectUri) : null;
  if (!callback || !['/callback', '/vendor/fayda/callback'].includes(callback.pathname)) {
    throw new Error('Fayda has an invalid callback URL. Ask your administrator to check the registered redirect.');
  }
  if (callback.origin !== frontendOrigin) {
    throw new Error(`Fayda is configured to return to ${callback.origin}. Open AICC at that address before starting verification.`);
  }
  return authorization.href;
}
