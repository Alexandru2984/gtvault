// Metadate per pagina: titlu, descriere, canonical, robots, Open Graph si JSON-LD.
export const SITE = {
  name: 'RewardHub · Generația Tech',
  origin: 'https://shop.micutu.com',
  description: 'Magazinul de recompense al comunității Generația Tech: câștigi AP din quiz-uri, Tech Wordle, misiuni și streak zilnic, apoi le transformi în tricouri, cursuri, mentorat și gadgeturi.',
};

function metaTag(attr, key) {
  let el = document.head.querySelector(`meta[${attr}="${key}"]`);
  if (!el) {
    el = document.createElement('meta');
    el.setAttribute(attr, key);
    document.head.append(el);
  }
  return el;
}

function linkTag(rel) {
  let el = document.head.querySelector(`link[rel="${rel}"]`);
  if (!el) {
    el = document.createElement('link');
    el.rel = rel;
    document.head.append(el);
  }
  return el;
}

/** Seteaza metadatele paginii curente. jsonld: obiect schema.org sau null. */
export function setMeta({ title, description, path = location.pathname, noindex = false, image = null, jsonld = null } = {}) {
  const full = title ? `${title} · RewardHub` : `${SITE.name} — premii pentru comunitatea tech`;
  document.title = full;
  const desc = (description || SITE.description).slice(0, 300);
  metaTag('name', 'description').content = desc;
  metaTag('name', 'robots').content = noindex ? 'noindex, nofollow' : 'index, follow, max-image-preview:large';
  const url = SITE.origin + path;
  linkTag('canonical').href = url;
  metaTag('property', 'og:title').content = full;
  metaTag('property', 'og:description').content = desc;
  metaTag('property', 'og:url').content = url;
  const preview = image ? SITE.origin + image : `${SITE.origin}/images/og-image.png`;
  metaTag('property', 'og:image').content = preview;
  metaTag('name', 'twitter:image').content = preview;
  metaTag('name', 'twitter:title').content = full;
  metaTag('name', 'twitter:description').content = desc;

  document.getElementById('page-jsonld')?.remove();
  if (jsonld) {
    const s = document.createElement('script');
    s.type = 'application/ld+json';
    s.id = 'page-jsonld';
    // JSON-LD nu se executa; caracterele "<" sunt escapate ca sa nu poata inchide tag-ul
    s.textContent = JSON.stringify(jsonld).replace(/</g, '\\u003c');
    document.head.append(s);
  }
}

/** Lista de navigare pentru motoarele de cautare: perechi [nume, cale]. */
export function breadcrumbSchema(items) {
  return {
    '@type': 'BreadcrumbList',
    itemListElement: items.map(([name, path], i) => ({ '@type': 'ListItem', position: i + 1, name, item: SITE.origin + path })),
  };
}

/**
 * Schema unui premiu, comuna paginii live si HTML-ului generat la build. Ratingul se include doar
 * in pagina live, unde este mereu actual; HTML-ul static se regenereaza numai la publicare.
 */
export function productSchema(reward, image, { rating = true } = {}) {
  const path = `/produs/${encodeURIComponent(reward.id)}`;
  const url = SITE.origin + path;
  return {
    '@context': 'https://schema.org',
    '@graph': [
      {
        '@type': 'Product',
        '@id': `${url}#produs`,
        name: reward.name,
        description: String(reward.fullDescription || reward.description || '').slice(0, 500),
        sku: reward.id,
        category: reward.category,
        image: SITE.origin + image,
        url,
        brand: { '@type': 'Brand', name: 'Generația Tech' },
        ...(rating && reward.reviewCount ? { aggregateRating: {
          '@type': 'AggregateRating', ratingValue: reward.rating, reviewCount: reward.reviewCount, bestRating: 5, worstRating: 1,
        } } : {}),
      },
      breadcrumbSchema([['Magazin', '/magazin'], [reward.category, `/magazin?cat=${encodeURIComponent(reward.category)}`], [reward.name, path]]),
    ],
  };
}
