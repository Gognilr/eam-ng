export function hasPermission(permissions: readonly string[] | undefined, required: string): boolean {
  return permissions?.includes(required) ?? false;
}
