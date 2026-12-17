/** UI visibility only. P7 must independently authorize every administrative request. */
export function canManageData(account: { papel?: string } | null | undefined): boolean {
  return account?.papel === "GESTOR" || account?.papel === "ADMINISTRADOR";
}
