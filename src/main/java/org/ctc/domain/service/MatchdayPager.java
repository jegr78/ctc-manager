package org.ctc.domain.service;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** Links from one matchday's table to the others. The last tab links to the current table. */
public record MatchdayPager(List<Tab> tabs, int selected) {

	public static final MatchdayPager NONE = new MatchdayPager(List.of(), 0);

	public record Tab(String label, String title, String href, boolean active) {
	}

	public MatchdayPager {
		tabs = List.copyOf(tabs);
	}

	public static MatchdayPager of(List<StandingsService.MatchdayPage> pages, int selected,
	                               Function<StandingsService.MatchdayPage, String> href) {
		var tabs = new ArrayList<Tab>();
		for (int i = 0; i < pages.size(); i++) {
			var page = pages.get(i);
			String title = page.matchday() == null ? page.label() : "After " + page.label();
			tabs.add(new Tab(page.label(), title, href.apply(page), i == selected));
		}
		return new MatchdayPager(tabs, selected);
	}

	public boolean isAvailable() {
		return tabs.size() > 1;
	}

	/** Whether the shown table leaves out later matchdays. */
	public boolean isPast() {
		return selected < tabs.size() - 1;
	}

	public Tab getPrevious() {
		return selected > 0 && isAvailable() ? tabs.get(selected - 1) : null;
	}

	public Tab getNext() {
		return isPast() ? tabs.get(selected + 1) : null;
	}

	public String getTitle() {
		return tabs.isEmpty() ? null : tabs.get(selected).title();
	}

	public String getLabel() {
		return tabs.isEmpty() ? null : tabs.get(selected).label();
	}
}
