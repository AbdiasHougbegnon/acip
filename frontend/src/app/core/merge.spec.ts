
import { emptyProfile, type ProfileData } from './types'
import { fold, mergeAll, mergeSection } from './merge'

const draft: ProfileData = {
  ...emptyProfile(),
  identity: { firstName: 'Alex', lastName: 'Exemple', email: 'alex@example.org' },
  experiences: [
    { company: 'Démo SAS', startDate: '2025-02', missions: ['API Java'] },
    { company: 'Autre SARL', startDate: '2023-06' },
  ],
  skills: [{ name: 'Java' }, { name: 'Spring Boot' }],
  preferences: { rhythm: '3 semaines / 1 semaine', locations: ['Paris'] },
}

describe('fold', () => {
  it('ignore accents, casse et ponctuation', () => {
    expect(fold('Démo S.A.S')).toBe(fold('demo sas'))
  })
})

describe('mergeSection', () => {
  it("ne remplit que les champs vides et garde ce que l'utilisateur a saisi", () => {
    const current = { ...emptyProfile(), identity: { firstName: 'Alexandre', email: '' } }
    const [merged, report] = mergeSection(current, draft, 'identity')
    expect(merged.identity.firstName).toBe('Alexandre')
    expect(merged.identity.email).toBe('alex@example.org')
    expect(merged.identity.lastName).toBe('Exemple')
    expect(report).toEqual({ added: 0, filled: 2 })
  })

  it("ajoute les éléments absents sans dupliquer ceux qui existent déjà", () => {
    const current = { ...emptyProfile(), experiences: [{ id: 'e1', company: 'DEMO sas', startDate: '2025-02', missions: ['corrigé'] }] }
    const [merged, report] = mergeSection(current, draft, 'experiences')
    expect(merged.experiences).toHaveLength(2)
    expect(merged.experiences[0].missions).toEqual(['corrigé'])
    expect(merged.experiences[1].company).toBe('Autre SARL')
    expect(report.added).toBe(1)
  })

  it('ne touche pas aux autres sections', () => {
    const current = { ...emptyProfile(), skills: [{ name: 'Python' }] }
    const [merged] = mergeSection(current, draft, 'experiences')
    expect(merged.skills).toEqual([{ name: 'Python' }])
  })
})

describe('mergeAll', () => {
  it('reprend tout le brouillon dans un profil vide', () => {
    const [merged, report] = mergeAll(emptyProfile(), draft)
    expect(merged.experiences).toHaveLength(2)
    expect(merged.skills).toHaveLength(2)
    expect(merged.preferences.rhythm).toBe('3 semaines / 1 semaine')
    expect(report.added).toBe(4)
  })
})
