//! Narrows a library by type, genre and release year, and says what is left to choose from.

use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// What the filters read from a saved title.
#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct LibraryFacts {
    #[serde(rename = "type")]
    pub media_type: String,
    /// "1994", or "2019-2023" for a series.
    #[serde(default)]
    pub release_info: Option<String>,
    #[serde(default)]
    pub genres: Vec<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct LibraryFilter {
    #[serde(rename = "type", default)]
    pub media_type: Option<String>,
    #[serde(default)]
    pub genre: Option<String>,
    /// 1990 for 1990 to 1999.
    #[serde(default)]
    pub decade: Option<i32>,
    /// A year of `decade`.
    #[serde(default)]
    pub year: Option<i32>,
}

/// The matching titles, and the values each filter can take with the other filters as they are.
/// Chosen values are always listed, so they can be turned off.
#[derive(Debug, Clone, Default, Serialize, PartialEq, Eq)]
pub struct FilteredLibrary {
    /// Places in the library.
    pub matches: Vec<usize>,
    pub types: Vec<String>,
    /// From A to Z.
    pub genres: Vec<String>,
    /// Newest first, like `years`.
    pub decades: Vec<i32>,
    /// Of the chosen decade.
    pub years: Vec<i32>,
}

pub fn filter_library(items: &[LibraryFacts], filter: &LibraryFilter) -> FilteredLibrary {
    let mut matches = Vec::new();
    let mut types = Vec::new();
    // Add-ons disagree about case, so a genre is listed once, as first written.
    let mut genres = BTreeMap::new();
    let (mut decades, mut years) = (Vec::new(), Vec::new());
    if let Some(genre) = &filter.genre {
        genres.insert(genre_key(genre), genre.trim().to_owned());
    }
    decades.extend(filter.decade);
    years.extend(filter.year);

    for (index, item) in items.iter().enumerate() {
        types.push(item.media_type.clone());
        let year = item.release_info.as_deref().and_then(release_year);
        let decade = year.map(decade_of);
        let of_type = filter
            .media_type
            .as_ref()
            .is_none_or(|kind| *kind == item.media_type);
        let of_genre = filter.genre.as_ref().is_none_or(|genre| {
            let genre = genre_key(genre);
            item.genres.iter().any(|other| genre_key(other) == genre)
        });
        let of_year = filter.decade.is_none_or(|chosen| decade == Some(chosen))
            && filter.year.is_none_or(|chosen| year == Some(chosen));
        if of_type && of_year {
            for genre in item.genres.iter().map(|genre| genre.trim()) {
                if !genre.is_empty() {
                    genres
                        .entry(genre_key(genre))
                        .or_insert_with(|| genre.to_owned());
                }
            }
        }
        if of_type && of_genre {
            decades.extend(decade);
            years.extend(year.filter(|year| filter.decade == Some(decade_of(*year))));
        }
        if of_type && of_genre && of_year {
            matches.push(index);
        }
    }
    types.sort_unstable();
    types.dedup();
    for values in [&mut decades, &mut years] {
        values.sort_unstable_by(|left, right| right.cmp(left));
        values.dedup();
    }
    FilteredLibrary {
        matches,
        types,
        genres: genres.into_values().collect(),
        decades,
        years,
    }
}

fn genre_key(genre: &str) -> String {
    genre.trim().to_lowercase()
}

fn decade_of(year: i32) -> i32 {
    year - year % 10
}

/// The first year in "2019-2023", "2019" or "12 May 2019".
fn release_year(info: &str) -> Option<i32> {
    info.split(|character: char| !character.is_ascii_digit())
        .find(|digits| digits.len() == 4)
        .and_then(|digits| digits.parse().ok())
        .filter(|year| (1870..2200).contains(year))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn library() -> Vec<LibraryFacts> {
        let item = |media_type: &str, info: &str, genres: &[&str]| LibraryFacts {
            media_type: media_type.into(),
            release_info: Some(info.into()),
            genres: genres.iter().map(|genre| genre.to_string()).collect(),
        };
        vec![
            item("movie", "1994", &["Drama", "Crime"]),
            item("movie", "1999", &["Sci-Fi"]),
            item("series", "2019–2023", &["drama ", "Comedy"]),
            item("series", "", &[]),
        ]
    }

    #[test]
    fn lists_only_what_the_library_has() {
        let all = filter_library(&library(), &LibraryFilter::default());
        assert_eq!(all.matches, [0, 1, 2, 3]);
        assert_eq!(all.types, ["movie", "series"]);
        assert_eq!(all.genres, ["Comedy", "Crime", "Drama", "Sci-Fi"]);
        assert_eq!(all.decades, [2010, 1990]);
        assert!(all.years.is_empty());
    }

    #[test]
    fn combines_filters_and_narrows_the_other_choices() {
        let filter = LibraryFilter {
            genre: Some("Drama".into()),
            decade: Some(1990),
            ..Default::default()
        };
        let found = filter_library(&library(), &filter);
        assert_eq!(found.matches, [0]);
        assert_eq!(found.genres, ["Crime", "Drama", "Sci-Fi"]);
        assert_eq!(found.decades, [2010, 1990]);
        assert_eq!(found.years, [1994]);

        let filter = LibraryFilter {
            media_type: Some("series".into()),
            genre: Some("DRAMA".into()),
            decade: Some(2010),
            year: Some(2019),
        };
        assert_eq!(filter_library(&library(), &filter).matches, [2]);
    }

    #[test]
    fn keeps_chosen_values_that_no_longer_match() {
        let filter = LibraryFilter {
            media_type: Some("series".into()),
            genre: Some("Sci-Fi".into()),
            decade: Some(1990),
            year: Some(1999),
        };
        let found = filter_library(&library(), &filter);
        assert!(found.matches.is_empty());
        assert_eq!(found.genres, ["Sci-Fi"]);
        assert_eq!((found.decades, found.years), (vec![1990], vec![1999]));
    }

    #[test]
    fn reads_the_first_year() {
        assert_eq!(release_year("2019-2023"), Some(2019));
        assert_eq!(release_year("12 May 2019"), Some(2019));
        assert_eq!(release_year("2021-"), Some(2021));
        assert_eq!(release_year("20190512"), None);
        assert_eq!(release_year("soon"), None);
    }
}
