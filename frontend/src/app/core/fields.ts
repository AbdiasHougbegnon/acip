import type { ListSection } from './types'

export type FieldType = 'text' | 'month' | 'select' | 'textarea' | 'lines' | 'tags' | 'checkbox' | 'number'

export type FieldSpec = {
  key: string
  label: string
  type: FieldType
  options?: { value: string; label: string }[]
  wide?: boolean
  /** Fait verrouillé : copié tel quel dans les CV, jamais réécrit par un agent. */
  locked?: boolean
}

const month = (key: string, label: string, locked = false): FieldSpec => ({ key, label, type: 'month', locked })

export const IDENTITY_FIELDS: FieldSpec[] = [
  { key: 'firstName', label: 'Prénom', type: 'text', locked: true },
  { key: 'lastName', label: 'Nom', type: 'text', locked: true },
  { key: 'email', label: 'E-mail', type: 'text', locked: true },
  { key: 'phone', label: 'Téléphone', type: 'text', locked: true },
  { key: 'address', label: 'Adresse', type: 'text', wide: true },
  { key: 'postalCode', label: 'Code postal', type: 'text' },
  { key: 'city', label: 'Ville', type: 'text' },
  { key: 'department', label: 'Département', type: 'text' },
  { key: 'linkedin', label: 'LinkedIn', type: 'text' },
  { key: 'github', label: 'GitHub', type: 'text' },
  { key: 'portfolio', label: 'Portfolio', type: 'text' },
]

export const PREFERENCE_FIELDS: FieldSpec[] = [
  { key: 'rhythm', label: "Rythme d'alternance", type: 'text', wide: true, locked: true },
  month('startDate', 'Date de début souhaitée', true),
  { key: 'durationMonths', label: 'Durée (mois)', type: 'number' },
  { key: 'locations', label: 'Lieux recherchés (séparés par des virgules)', type: 'tags', wide: true },
  {
    key: 'remote',
    label: 'Télétravail',
    type: 'select',
    options: [
      { value: 'PRESENTIEL', label: 'Présentiel' },
      { value: 'HYBRIDE', label: 'Hybride' },
      { value: 'TELETRAVAIL', label: 'Télétravail' },
      { value: 'INDIFFERENT', label: 'Indifférent' },
    ],
  },
]

const CONTRACTS = ['STAGE', 'ALTERNANCE', 'CDD', 'CDI', 'FREELANCE', 'AUTRE'].map((v) => ({
  value: v,
  label: v.charAt(0) + v.slice(1).toLowerCase(),
}))

const LEVELS = [
  { value: 'NOTIONS', label: 'Notions' },
  { value: 'INTERMEDIAIRE', label: 'Intermédiaire' },
  { value: 'AVANCE', label: 'Avancé' },
  { value: 'EXPERT', label: 'Expert' },
]

export type ListSpec = {
  title: string
  addLabel: string
  itemLabel: (item: Record<string, unknown>) => string
  fields: FieldSpec[]
}

const join = (...parts: unknown[]) => parts.filter(Boolean).join(' — ')

export const LIST_SPECS: Record<ListSection, ListSpec> = {
  education: {
    title: 'Formations et diplômes',
    addLabel: 'Ajouter une formation',
    itemLabel: (e) => join(e['degree'] || e['program'], e['school']) || 'Nouvelle formation',
    fields: [
      { key: 'school', label: 'École', type: 'text', locked: true },
      { key: 'program', label: 'Formation', type: 'text', locked: true },
      { key: 'degree', label: 'Diplôme préparé', type: 'text', locked: true },
      { key: 'degreeLevel', label: 'Niveau (ex. Bac+5)', type: 'text', locked: true },
      { key: 'specialty', label: 'Spécialité', type: 'text' },
      month('startDate', 'Début', true),
      month('endDate', 'Fin', true),
      { key: 'current', label: 'En cours', type: 'checkbox' },
    ],
  },
  certifications: {
    title: 'Certifications',
    addLabel: 'Ajouter une certification',
    itemLabel: (c) => String(c['name'] || 'Nouvelle certification'),
    fields: [
      { key: 'name', label: 'Certification', type: 'text', locked: true },
      { key: 'issuer', label: 'Organisme', type: 'text', locked: true },
      month('date', 'Date', true),
    ],
  },
  experiences: {
    title: 'Expériences',
    addLabel: 'Ajouter une expérience',
    itemLabel: (e) => join(e['title'], e['company']) || 'Nouvelle expérience',
    fields: [
      { key: 'company', label: 'Entreprise', type: 'text', locked: true },
      { key: 'title', label: 'Intitulé', type: 'text' },
      { key: 'contractType', label: 'Contrat', type: 'select', options: CONTRACTS, locked: true },
      { key: 'location', label: 'Lieu', type: 'text' },
      month('startDate', 'Début', true),
      month('endDate', 'Fin (vide si en cours)', true),
      { key: 'missions', label: 'Missions (une par ligne)', type: 'lines', wide: true },
      { key: 'achievements', label: 'Réalisations (une par ligne)', type: 'lines', wide: true },
      { key: 'technologies', label: 'Technologies (séparées par des virgules)', type: 'tags', wide: true },
    ],
  },
  projects: {
    title: 'Projets',
    addLabel: 'Ajouter un projet',
    itemLabel: (p) => String(p['name'] || 'Nouveau projet'),
    fields: [
      { key: 'name', label: 'Nom', type: 'text' },
      { key: 'url', label: 'Lien', type: 'text' },
      { key: 'description', label: 'Description', type: 'textarea', wide: true },
      { key: 'role', label: 'Ton rôle', type: 'text', wide: true },
      { key: 'results', label: 'Résultats', type: 'textarea', wide: true },
      { key: 'technologies', label: 'Technologies (séparées par des virgules)', type: 'tags', wide: true },
    ],
  },
  skills: {
    title: 'Compétences',
    addLabel: 'Ajouter une compétence',
    itemLabel: (s) => String(s['name'] || 'Nouvelle compétence'),
    fields: [
      { key: 'name', label: 'Compétence', type: 'text' },
      { key: 'category', label: 'Catégorie', type: 'text' },
      { key: 'level', label: 'Niveau', type: 'select', options: LEVELS },
    ],
  },
  languages: {
    title: 'Langues',
    addLabel: 'Ajouter une langue',
    itemLabel: (l) => String(l['name'] || 'Nouvelle langue'),
    fields: [
      { key: 'name', label: 'Langue', type: 'text' },
      { key: 'level', label: 'Niveau (ex. B2, courant)', type: 'text' },
    ],
  },
}
