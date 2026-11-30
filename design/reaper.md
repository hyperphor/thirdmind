# Reaper replacement / enhancementa

Reaper is a tool I wrote to trim unnecessary open browser tabs (eg political blogs, social media). See /opt/mt/repos/reaper

This proposal is to add a feature to thirdmind that generalizes this.

If something was tracking my browsing, then I could easily just have the 3 tabs I was currently interesed open, and if I wanted to go back to the others it would be a trivial operation.

Vision: a browser that is actually smart. Current web browsers are insanely dumb.

Note: there have no doubt been many other projects like this because it is kind of obvious. Should reserarch I suppose. 

Note: already dod a big design doc in reaper; prob import here.


# Use cases
## Reaper basics
Flush the accumulation of useless tabs

separate task, separate branch – something that gathers all open browser tabs (based on reaper, /opt/mt/repos/reaper/ ). Part of thirdmind because it could eventually go into knowledge graph. For now – gather the info, cluster tabs by topic / goal / site . 


## Clustering

I have 546 browser tabs open now. Pathological I know. Presumably they address different goals/topics and it would be less overwhelming if they were grouped somehow.

Note: having the traversal history would be very useful here. Not sure if you can get that from Browser API. If Thirdmind was monitoring the browser in real time then it could capture the history (this page was linked frim that page).

The clustering should be informed by the knowledge graph and its implicit or explicit ontology. 


## Summarization

A web page or cluster could be summarized by LLM.

Q: and how is this shown to the user and/or stored? 

## Storing in KB

Why not store FULL BROWSING HISTORY? I mean it's a lot, but databases are capacious.

Same database as PKG. I suppose a different table though. If there is PKG page for a web page or site that can be represented with special link.,


## Monitoring over time

Reaper just works on current tabs. If browse history is stored, you can track if you keep coming back to a page/site.


# Competition

https://512pixels.net/2026/11/introducing-cruiser/ (bookmark manager, but sounds lame compared to what I've got in mind)
  via https://www.manton.org/2026/11/23/stephen-hackett-built-an-app.html

Although it suggests that ThirdMind could be a Mac desktop app. I've been thinking of it as more like a background thing, it uses Logseq and a local web server for the user-visible parts.
But for high-touch interaction maybe desktop could be an option. I've got zero experience developing in that stack but hey, who needs that nowadays?

# Tech notes
## AppleScript
is pretty limited; if you made a browser extension it could get more info like tab age (although that could be derived by running on a chronjob)

## Use Jev to categorize and rate pages by priority

Note: the new version of Tab Manager does some kind of frouping but its not very intelligent.

Note: Jev code exists in ellum, use it if it makes sense

