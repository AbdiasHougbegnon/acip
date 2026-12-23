/** Vrai quand la liste et le détail tiennent côte à côte (même seuil que .split dans styles.css). */
export function isWide(): boolean {
  return globalThis.matchMedia?.('(min-width: 941px)').matches ?? false
}
