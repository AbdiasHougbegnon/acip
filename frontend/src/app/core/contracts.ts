/** Famille de contrat calculée par le backend (intitulé, analyse, texte de l'annonce). */
export type ContractKind = 'STAGE' | 'ALTERNANCE' | 'CDI' | 'CDD' | 'EMPLOI'

/** EMPLOI, comme filtre, regroupe CDI, CDD et les emplois dont l'annonce ne précise pas le contrat. */
export const CONTRACT_FILTERS: { id: '' | ContractKind; label: string }[] = [
  { id: '', label: 'Tous' },
  { id: 'STAGE', label: 'Stages' },
  { id: 'ALTERNANCE', label: 'Alternances' },
  { id: 'EMPLOI', label: 'Emplois' },
  { id: 'CDI', label: 'CDI' },
  { id: 'CDD', label: 'CDD' },
]

export const CONTRACT_LABELS: Record<ContractKind, string> = {
  STAGE: 'Stage',
  ALTERNANCE: 'Alternance',
  CDI: 'CDI',
  CDD: 'CDD',
  EMPLOI: 'Emploi',
}

export function matchesContract(kind: ContractKind, filter: string | undefined): boolean {
  if (!filter) return true
  return kind === filter || (filter === 'EMPLOI' && (kind === 'CDI' || kind === 'CDD'))
}
