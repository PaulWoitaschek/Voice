#!/usr/bin/env node
import { createSign } from "node:crypto";
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { parseArgs } from "node:util";
import { Exit, fail } from "./lib/cli.ts";

// Creates or updates the supporter subscriptions and tips on Google Play from a config file: prices,
// localized titles, descriptions and benefits. Running it again updates what's there.
//
// Each price is used as is in the US and in every euro country. Google Play converts it for all other
// countries, the same way the Play Console does.

const DEFAULT_LANGUAGE = "en-US";
const TIP_PURCHASE_OPTION = "buy";
const SCOPE = "https://www.googleapis.com/auth/androidpublisher";

type Json = any;

interface Money {
  currencyCode: string;
  units?: string;
  nanos?: number;
}

interface Prices {
  regionsVersion: string;
  regions: [string, Money][];
  otherRegionsUsd: Money;
  otherRegionsEur: Money;
}

function money(amount: string, currencyCode: string): Money {
  const [units = "0", fraction = ""] = amount.split(".");
  return { currencyCode, units: String(BigInt(units)), nanos: Number(fraction.padEnd(9, "0").slice(0, 9)) };
}

// money in JSON leaves out units and nanos that are zero
function format(value: Money): string {
  const total = BigInt(value.units ?? "0") * 1_000_000_000n + BigInt(value.nanos ?? 0);
  const fraction = (total % 1_000_000_000n).toString().padStart(9, "0").replace(/0+$/, "");
  return `${total / 1_000_000_000n}${fraction ? `.${fraction}` : ""} ${value.currencyCode}`;
}

function summary(prices: Prices): string {
  const byRegion = new Map(prices.regions);
  const shown = ["US", "DE", "GB", "CH", "JP", "IN", "BR"].flatMap((region) => {
    const price = byRegion.get(region);
    return price ? [`${region} ${format(price)}`] : [];
  });
  return `${shown.join(", ")}, ${prices.regions.length} regions`;
}

function single<T>(items: T[], predicate: (item: T) => boolean): T {
  const matches = items.filter(predicate);
  if (matches.length !== 1) {
    fail(`Expected one match, found ${matches.length}.`);
  }
  return matches[0]!;
}

class PlayApi {
  private readonly account: { client_email: string; private_key: string; token_uri?: string };
  private token: { value: string; expiresAt: number } | undefined;

  constructor(serviceAccount: string) {
    this.account = JSON.parse(readFileSync(serviceAccount, "utf8"));
  }

  private async accessToken(): Promise<string> {
    if (this.token && Date.now() < this.token.expiresAt) {
      return this.token.value;
    }
    const tokenUri = this.account.token_uri ?? "https://oauth2.googleapis.com/token";
    const now = Math.floor(Date.now() / 1000);
    const encode = (part: object) => Buffer.from(JSON.stringify(part)).toString("base64url");
    const unsigned = `${encode({ alg: "RS256", typ: "JWT" })}.${encode({
      iss: this.account.client_email,
      scope: SCOPE,
      aud: tokenUri,
      iat: now,
      exp: now + 3600,
    })}`;
    const signature = createSign("RSA-SHA256").update(unsigned).sign(this.account.private_key, "base64url");
    const response = await fetch(tokenUri, {
      method: "POST",
      body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion: `${unsigned}.${signature}` }),
    });
    const text = await response.text();
    if (!response.ok) {
      fail(`The service account couldn't sign in, ${response.status}:\n${text}`);
    }
    const { access_token, expires_in } = JSON.parse(text);
    this.token = { value: access_token, expiresAt: Date.now() + (expires_in - 60) * 1000 };
    return access_token;
  }

  async convert(packageName: string, price: string): Promise<Prices> {
    const response = await this.request("POST", `applications/${packageName}/pricing:convertRegionPrices`, { price: money(price, "USD") });
    const euro = money(price, "EUR");
    const regions: [string, Money][] = Object.values<Json>(response.convertedRegionPrices)
      .map((converted): [string, Money] => [converted.regionCode, converted.price.currencyCode === "EUR" ? euro : converted.price])
      .sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0));
    const otherRegions = response.convertedOtherRegionsPrice;
    return {
      regionsVersion: response.regionVersion.version,
      regions,
      otherRegionsUsd: otherRegions.usdPrice,
      otherRegionsEur: otherRegions.eurPrice,
    };
  }

  async request(method: string, path: string, body: object, query: Record<string, string> = {}): Promise<Json> {
    const queryString = Object.entries(query)
      .map(([key, value]) => `${key}=${encodeURIComponent(value)}`)
      .join("&");
    const url = `https://androidpublisher.googleapis.com/androidpublisher/v3/${path}${queryString ? `?${queryString}` : ""}`;
    const response = await fetch(url, {
      method,
      headers: { Authorization: `Bearer ${await this.accessToken()}`, "Content-Type": "application/json; charset=utf-8" },
      body: JSON.stringify(body),
    });
    const text = await response.text();
    if (!response.ok) {
      fail(`${method} ${path} failed with ${response.status}:\n${text}`);
    }
    return JSON.parse(text.trim() || "{}");
  }
}

function subscription(packageName: string, product: Json, listings: Record<string, Json>, prices: Prices) {
  return {
    packageName,
    productId: product.productId,
    listings: Object.entries(listings).map(([language, texts]) => {
      const listing = texts[product.listing];
      return { languageCode: language, title: listing.title, description: listing.description, benefits: texts.benefits };
    }),
    basePlans: [
      {
        basePlanId: product.basePlanId,
        autoRenewingBasePlanType: {
          billingPeriodDuration: product.billingPeriod,
          resubscribeState: "RESUBSCRIBE_STATE_ACTIVE",
          legacyCompatible: true,
        },
        regionalConfigs: prices.regions.map(([regionCode, price]) => ({ regionCode, newSubscriberAvailability: true, price })),
        otherRegionsConfig: { newSubscriberAvailability: true, usdPrice: prices.otherRegionsUsd, eurPrice: prices.otherRegionsEur },
      },
    ],
  };
}

function tip(packageName: string, product: Json, listings: Record<string, Json>, prices: Prices) {
  return {
    packageName,
    productId: product.productId,
    listings: Object.entries(listings).map(([language, texts]) => {
      const listing = texts[product.listing];
      return { languageCode: language, title: listing.title, description: listing.description };
    }),
    purchaseOptions: [
      {
        purchaseOptionId: TIP_PURCHASE_OPTION,
        buyOption: {
          // the app reads the price through the backwards compatible purchase option
          legacyCompatible: true,
          multiQuantityEnabled: false,
        },
        regionalPricingAndAvailabilityConfigs: prices.regions.map(([regionCode, price]) => ({ regionCode, price, availability: "AVAILABLE" })),
        newRegionsConfig: { usdPrice: prices.otherRegionsUsd, eurPrice: prices.otherRegionsEur, availability: "AVAILABLE" },
      },
    ],
  };
}

function validate(config: Json, listings: Record<string, Json>) {
  const errors: string[] = [];
  const checkLength = (what: string, text: string, max: number) => {
    const length = [...text].length;
    if (length > max) {
      errors.push(`${what} is ${length} characters long, at most ${max} are allowed: ${text}`);
    }
  };
  if (!(DEFAULT_LANGUAGE in listings)) {
    errors.push(`The listings miss the default language ${DEFAULT_LANGUAGE}`);
  }
  for (const [language, texts] of Object.entries(listings)) {
    const benefits: string[] = texts.benefits ?? [];
    if (benefits.length > 4) {
      errors.push(`${language} has ${benefits.length} benefits, at most 4 are allowed`);
    }
    for (const benefit of benefits) {
      checkLength(`A ${language} benefit`, benefit, 40);
    }
    for (const [products, maxDescription] of [
      ["subscriptions", 80],
      ["tips", 200],
    ] as const) {
      const keys = new Set<string>(config[products].map((product: Json) => product.listing));
      for (const key of keys) {
        const listing = texts[key];
        if (listing === undefined) {
          errors.push(`${language} misses the listing ${key}`);
        } else {
          checkLength(`The ${language} title of ${key}`, listing.title, 55);
          checkLength(`The ${language} description of ${key}`, listing.description, maxDescription);
        }
      }
    }
  }
  if (errors.length) {
    fail(errors.join("\n"));
  }
}

async function playProducts(configFile: string, serviceAccount: string, dryRun: boolean) {
  const config = JSON.parse(readFileSync(configFile, "utf8"));
  const packageName: string = config.packageName;
  const listings: Record<string, Json> = config.listings;
  validate(config, listings);

  const api = new PlayApi(serviceAccount);
  const prices = new Map<string, Prices>();
  const pricesFor = async (price: string) => {
    if (!prices.has(price)) {
      prices.set(price, await api.convert(packageName, price));
    }
    return prices.get(price)!;
  };
  const outDir = join("build", "play_products");
  if (dryRun) {
    mkdirSync(outDir, { recursive: true });
  }

  for (const product of config.subscriptions) {
    const { productId, basePlanId } = product;
    const price = await pricesFor(product.price);
    const body = subscription(packageName, product, listings, price);
    console.log(`${productId}: ${summary(price)}`);
    if (dryRun) {
      writeFileSync(join(outDir, `${productId}.json`), JSON.stringify(body, null, 4));
      continue;
    }
    const updated = await api.request("PATCH", `applications/${packageName}/subscriptions/${productId}`, body, {
      updateMask: "listings,basePlans",
      allowMissing: "true",
      "regionsVersion.version": price.regionsVersion,
    });
    const state = single<Json>(updated.basePlans, (plan) => plan.basePlanId === basePlanId).state;
    if (state !== "ACTIVE") {
      await api.request("POST", `applications/${packageName}/subscriptions/${productId}/basePlans/${basePlanId}:activate`, {
        packageName,
        productId,
        basePlanId,
      });
      console.log(`  activated ${basePlanId}`);
    }
  }

  for (const product of config.tips) {
    const { productId } = product;
    const price = await pricesFor(product.price);
    const body = tip(packageName, product, listings, price);
    console.log(`${productId}: ${summary(price)}`);
    if (dryRun) {
      writeFileSync(join(outDir, `${productId}.json`), JSON.stringify(body, null, 4));
      continue;
    }
    const updated = await api.request("PATCH", `applications/${packageName}/onetimeproducts/${productId}`, body, {
      updateMask: "listings,purchaseOptions",
      allowMissing: "true",
      "regionsVersion.version": price.regionsVersion,
    });
    const state = single<Json>(updated.purchaseOptions, (option) => option.purchaseOptionId === TIP_PURCHASE_OPTION).state;
    if (state !== "ACTIVE") {
      await api.request("POST", `applications/${packageName}/oneTimeProducts/${productId}/purchaseOptions:batchUpdateStates`, {
        requests: [{ activatePurchaseOptionRequest: { packageName, productId, purchaseOptionId: TIP_PURCHASE_OPTION } }],
      });
      console.log(`  activated ${TIP_PURCHASE_OPTION}`);
    }
  }
  if (dryRun) {
    console.log(`Nothing was uploaded. The requests are in ${outDir}`);
  }
}

if (import.meta.main) {
  try {
    const { values } = parseArgs({
      options: {
        config: { type: "string", default: "fastlane/play_products.json" },
        "service-account": { type: "string", default: "app/play_service_account.json" },
        "dry-run": { type: "boolean", default: false },
        help: { type: "boolean", short: "h" },
      },
    });
    if (values.help) {
      console.log(
        "Creates or updates the supporter subscriptions and tips on Google Play\n\n" +
          "--config <file>           The products, prices and listings (default: fastlane/play_products.json)\n" +
          "--service-account <file>  Service account with access to the Play Console (default: app/play_service_account.json)\n" +
          "--dry-run                 Only converts the prices and writes what would be uploaded to build/play_products",
      );
    } else {
      for (const file of [values.config, values["service-account"]]) {
        if (!existsSync(file)) {
          fail(`${file} doesn't exist.`);
        }
      }
      await playProducts(values.config, values["service-account"], values["dry-run"]);
    }
  } catch (error) {
    if (!(error instanceof Exit) && !String((error as { code?: string }).code).startsWith("ERR_PARSE_ARGS")) {
      throw error;
    }
    console.error((error as Error).message);
    process.exitCode = 1;
  }
}
