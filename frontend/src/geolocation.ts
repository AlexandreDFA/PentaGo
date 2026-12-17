import { t } from "./i18n.ts";
export function locationBlockReason(): string | null {
  if (!window.isSecureContext)
    return t("A localização exige uma ligação HTTPS segura. Abre o PentaGo no navegador através do endereço HTTPS.");
  if (!navigator.geolocation)
    return t("Este navegador não disponibiliza localização. Abre o endereço no Safari ou Chrome, ou escolhe a origem no mapa.");
  const policy = document as Document & {
    permissionsPolicy?: { allowsFeature: (feature: string) => boolean };
    featurePolicy?: { allowsFeature: (feature: string) => boolean };
  };
  const active = policy.permissionsPolicy ?? policy.featurePolicy;
  if (
    typeof active?.allowsFeature === "function" &&
    !active.allowsFeature("geolocation")
  )
    return t("A política de permissões deste endereço bloqueia a localização. Abre o link diretamente no Safari ou Chrome; se continuar, informa o responsável pelo protótipo.");
  return null;
}
export function locationFailure(
  code: number,
  permission?: PermissionState,
): string {
  if (code === 1)
    return (
      (permission === "denied"
        ? t("O navegador tem a localização bloqueada para este endereço. ")
        : t("A localização foi recusada ou bloqueada. ")) +
      t("Nas permissões deste site, permite Localização. Confirma também que o Safari/Chrome tem acesso à localização nas definições do dispositivo. Se abriste o link no WhatsApp, abre-o no Safari ou Chrome.")
    );
  if (code === 2)
    return t("Não foi possível determinar a tua localização. Confirma que os serviços de localização do dispositivo estão ativos e tenta novamente, ou escolhe a origem no mapa.");
  if (code === 3)
    return t("O pedido de localização excedeu o tempo disponível. Tenta novamente numa zona com melhor sinal, ou escolhe a origem no mapa.");
  return t("Não foi possível obter a localização. Tenta novamente ou escolhe a origem no mapa.");
}
